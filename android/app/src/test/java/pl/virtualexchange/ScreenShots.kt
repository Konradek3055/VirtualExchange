package pl.virtualexchange

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assume
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import pl.virtualexchange.data.Api
import pl.virtualexchange.local.OfflineMarket
import pl.virtualexchange.ui.InstrumentScreen
import pl.virtualexchange.ui.MiningScreen
import pl.virtualexchange.ui.ProductionScreen
import pl.virtualexchange.ui.Store
import pl.virtualexchange.ui.TvHomeTab
import pl.virtualexchange.ui.TvMarketTab
import pl.virtualexchange.ui.TvTradeTab
import pl.virtualexchange.ui.VeTheme
import java.io.File
import java.math.BigDecimal

/**
 * Zrzuty ekranów na prawdziwych danych symulacji (uruchamiane tylko z -Dscreens=true w osobnym zadaniu CI).
 * Pozwalają obejrzeć interfejs bez telefonu.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h860dp-xxhdpi")
class ScreenShots {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    companion object {
        private var market: OfflineMarket? = null
        private var company = ""

        /** Jeden wspólny rynek: kilka godzin handlu, kopalnia gracza i firma z łańcuchem produkcji. */
        fun prepared(): OfflineMarket = market ?: run {
            var now = System.currentTimeMillis() - 3_600_000L
            val m = OfflineMarket(seed = 77, wallClock = { now })
            m.engine.grantAsset(m.playerId, "USD", BigDecimal("150000"))
            m.miningAction("location", JSONObject().put("location", "garage"))
            m.miningAction("buy", JSONObject().put("model", "rig6p"))
            m.miningAction("buy", JSONObject().put("model", "nx3070").put("qty", 4))
            m.miningAction("buy", JSONObject().put("model", "nx4090"))
            m.miningAction("buy", JSONObject().put("model", "hf_s19"))
            val id = m.foundPrivateCompany("Zielona Dolina", "Żywność z własnych pól", "food", "sp_zoo", BigDecimal("90000")).getString("business_id")
            repeat(60) { now += 60_000L; m.step() }
            m.completeTechForTest(id, "food")
            m.buildFacility(id, "farm", 24.0, 24.0)
            m.buildFacility(id, "food_plant", 264.0, 24.0)
            m.buildFacility(id, "store", 504.0, 24.0)
            m.linkFacilities(id, 1, 2); m.linkFacilities(id, 2, 3)
            m.manageCompanyStaff(id, "hire", 15)
            m.startResearch(id, "energy")
            repeat(1200) { now += 3000; m.step() }
            company = id
            market = m
            m
        }
    }

    @Before fun onlyOnDemand() {
        Assume.assumeTrue("zrzuty tylko z -Dscreens=true", System.getProperty("screens") == "true")
        Api.installMarketForTests(prepared())
    }

    private fun store(symbol: String = "BTC"): Store = Store().also { s ->
        s.selected = symbol
        runBlocking { s.refreshAll() }
    }

    /** Upływ czasu: prawdziwy (wątki IO) i wirtualny (zegar Compose), plus kolejka głównego wątku. */
    private fun tick() {
        Thread.sleep(80)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        rule.mainClock.advanceTimeBy(160)
    }

    private fun shot(name: String, settleMs: Long = 2500, before: () -> Unit = {}, content: @Composable () -> Unit) {
        rule.mainClock.autoAdvance = false
        rule.setContent { VeTheme { content() } }
        var waited = 0L
        while (waited < settleMs) { tick(); waited += 160 }
        before()
        repeat(12) { tick() }
        // Rysowanie widoku do bitmapy (programowo) – działa w Robolectric z natywną grafiką.
        var bmp: Bitmap? = null
        rule.runOnUiThread {
            val view = rule.activity.window.decorView
            val b = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(android.graphics.Canvas(b))
            bmp = b
        }
        val dir = File("build/screens").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp!!.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun studioSpec(genre: String, kind: String = "game", q: Float = 80f) = pl.virtualexchange.games.GameSpec(
        4242, kind, genre, "medium", mapOf("design" to q, "code" to q, "art" to q, "sound" to q, "polish" to q,
            "story" to q, "motion" to q), 1f, 0.2f, "Neon Lis")


    @Test fun studioPlatformer() = shot("40-gra-platformowka", 3000) { pl.virtualexchange.games.StudioPlayer("Neon Lis", "Studio Test", studioSpec("platformer")) {} }
    @Test fun studioShooter() = shot("41-gra-strzelanka", 6000) { pl.virtualexchange.games.StudioPlayer("Neon Lis", "Studio Test", studioSpec("shooter")) {} }
    @Test fun studioRacing() = shot("42-gra-wyscigi", 4000) { pl.virtualexchange.games.StudioPlayer("Neon Lis", "Studio Test", studioSpec("racing")) {} }
    @Test fun studioPuzzle() = shot("43-gra-logiczna", 3000) { pl.virtualexchange.games.StudioPlayer("Neon Lis", "Studio Test", studioSpec("puzzle")) {} }
    @Test fun studioTower() = shot("44-gra-tower-defense", 3000) { pl.virtualexchange.games.StudioPlayer("Neon Lis", "Studio Test", studioSpec("tower")) {} }
    @Test fun studioDungeon() = shot("45-gra-roguelike", 3000) { pl.virtualexchange.games.StudioPlayer("Neon Lis", "Studio Test", studioSpec("dungeon")) {} }
    @Test fun studioRhythm() = shot("46-gra-rytmiczna", 5000) { pl.virtualexchange.games.StudioPlayer("Neon Lis", "Studio Test", studioSpec("rhythm")) {} }
    @Test fun studioWeakGame() = shot("47-gra-slaba", 3000) { pl.virtualexchange.games.StudioPlayer("Słaby Lis", "Studio Test", studioSpec("platformer", q = 15f)) {} }
    @Test fun studioFilm() = shot("48-animacja", 7000) { pl.virtualexchange.games.StudioPlayer("Kosmiczny Kot", "Studio Test", studioSpec("scifi", "anim")) {} }
    @Test fun studioFilmFairy() = shot("49-animacja-bajka", 9000) { pl.virtualexchange.games.StudioPlayer("Złoty Zamek", "Studio Test", studioSpec("fairy", "anim")) {} }

    @Test fun serverConnection() {
        val s = store()
        Api.serverState.value = Api.ServerState(Api.ServerState.Phase.CONNECTED, "Serwer główny", "https://gra.przyklad.dpdns.org/", "Europa · Polska")
        shot("26-serwer-online") {
            androidx.compose.foundation.layout.Column(
                androidx.compose.ui.Modifier.background(pl.virtualexchange.ui.Tv.Bg).padding(16.dp),
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(16.dp),
            ) {
                pl.virtualexchange.ui.ServerConnection(s, kotlinx.coroutines.MainScope(), manual = false)
                pl.virtualexchange.ui.ManualServerControls(s, kotlinx.coroutines.MainScope(), manual = false) {}
            }
        }
    }

    @Test fun home() { val s = store(); shot("01-start") { TvHomeTab(s, {}, {}, {}, {}, {}) } }

    @Test fun markets() { val s = store(); shot("02-rynki") { TvMarketTab(s) {} } }

    @Test fun instrumentTicket() { val s = store("BTC"); shot("25-wykres-zlecenie", settleMs = 3000, before = {
        rule.onNodeWithText("Kup").performClick()
    }) { InstrumentScreen(s, {}, {}) } }

    @Test fun instrument() { val s = store("BTC"); shot("03-instrument-btc") { InstrumentScreen(s, {}, {}) } }

    @Test fun instrumentCompany() { val s = store("NRVA"); shot("04-instrument-nrva", before = {
        rule.onNodeWithText("Spółka").performClick()
    }) { InstrumentScreen(s, {}, {}) } }

    @Test fun trade() { val s = store("AAPL"); shot("05-handel") { TvTradeTab(s, kotlinx.coroutines.MainScope()) } }

    @Test fun mining() { val s = store(); shot("06-kopalnia", settleMs = 3500) { MiningScreen(s) {} } }

    @Test fun miningNetworks() { val s = store(); shot("07-kopalnia-sieci", settleMs = 3500, before = {
        rule.onNodeWithText("Sieci").performClick()
    }) { MiningScreen(s) {} } }

    @Test fun production() { val s = store(); shot("08-produkcja", settleMs = 3500) { ProductionScreen(s, company) {} } }

    @Test fun techTree() { val s = store(); shot("09-drzewo", settleMs = 3500, before = {
        rule.onNodeWithText("Drzewo").performClick()
        repeat(15) { tick() }
    }) { ProductionScreen(s, company) {} } }

    @Test fun techTreeManagement() { val s = store(); shot("10-drzewo-zarzadzanie", settleMs = 3500, before = {
        rule.onNodeWithText("Zarządzanie").performClick()
        repeat(15) { tick() }
    }) { ProductionScreen(s, company, 1) {} } }

    @Test fun introFirst() { shot("11-intro-1-logo", settleMs = 2900) { pl.virtualexchange.ui.FirstLaunchIntro {} } }

    private fun introScene(name: String, nexts: Int) = shot(name, settleMs = 400, before = {
        repeat(nexts) { rule.onNodeWithText("Dalej ›").performClick(); repeat(2) { tick() } }
        repeat(14) { tick() }
    }) { pl.virtualexchange.ui.FirstLaunchIntro {} }

    @Test fun introMarket() = introScene("11-intro-2-gielda", 1)
    @Test fun introBots() = introScene("11-intro-3-boty", 2)
    @Test fun introCompany() = introScene("11-intro-4-firmy", 3)
    @Test fun introMining() = introScene("11-intro-5-kopalnia", 4)
    @Test fun introStart() = introScene("11-intro-6-start", 5)

    @Test fun introQuick() { shot("12-intro-krotkie", settleMs = 640) { pl.virtualexchange.ui.QuickSplash(holdForPreview = true) {} } }

    @Test fun arcadeDemo() { shot("13-gpu-breaker", settleMs = 800, before = {
        rule.onNodeWithText("Bear Breaker").performClick()
        repeat(10) { tick() }
    }) { pl.virtualexchange.ui.GpuArcade(listOf("NX 3070", "NX 3070", "NX 4090"), 321.0, 790.0) {} } }

    @Test fun arcadeGame() { shot("14-gpu-gra", settleMs = 800, before = {
        rule.onNodeWithText("Candle Flyer").performClick()
        repeat(4) { tick() }
    }) { pl.virtualexchange.ui.GpuArcade(listOf("NX 4090"), 135.0, 320.0) {} } }

    @Test fun devPanel() { val s = store(); shot("15-panel-dewelopera") { pl.virtualexchange.ui.DevScreen(s, onArcade = {}) } }

    @Test fun profile() { val s = store(); shot("16-profil") { pl.virtualexchange.ui.ProfileScreen(s, null) } }

    @Test fun changelog() { val s = store(); shot("17-co-nowego") { pl.virtualexchange.ui.ChangelogScreen(s) } }

    @Test fun miningShop() { val s = store(); shot("18-kopalnia-sklep", settleMs = 3500, before = {
        rule.onNodeWithText("Sklep").performClick()
    }) { MiningScreen(s) {} } }

    @Test fun companies() { val s = store(); shot("19-firmy", settleMs = 3000) {
        pl.virtualexchange.ui.TvCompanyTab(s, kotlinx.coroutines.MainScope())
    } }

    @Test fun foundingCompare() { val s = store(); shot("22-zakladanie-porownanie", settleMs = 3500, before = {
        rule.onNodeWithText("Załóż nową firmę").performClick()
        repeat(8) { tick() }
        rule.onNodeWithText("Porównaj kraje dla tego biznesu").performClick()
    }) { pl.virtualexchange.ui.TvCompanyTab(s, kotlinx.coroutines.MainScope()) } }

    @Test fun portfolio() { val s = store(); shot("20-portfel") { pl.virtualexchange.ui.TvPortfolioTab(s, kotlinx.coroutines.MainScope()) } }

    /** Te same ekrany po angielsku (słownik z assets). */
    private fun english(block: () -> Unit) {
        val ctx = org.robolectric.RuntimeEnvironment.getApplication()
        pl.virtualexchange.ui.I18n.init(ctx)
        pl.virtualexchange.ui.I18n.set(ctx, "en")
        try { block() } finally { pl.virtualexchange.ui.I18n.set(ctx, "pl") }
    }

    @Test fun homeEnglish() = english { val s = store(); shot("21-start-en") { TvHomeTab(s, {}, {}, {}, {}, {}) } }

    @Test fun miningShopEnglish() = english { val s = store(); shot("22-kopalnia-sklep-en", settleMs = 3500, before = {
        rule.onNodeWithText("Store").performClick()
    }) { MiningScreen(s) {} } }

    @Test fun productionEnglish() = english { val s = store(); shot("23-firmy-en", settleMs = 3000) {
        pl.virtualexchange.ui.TvCompanyTab(s, kotlinx.coroutines.MainScope())
    } }

    @Test fun introEnglish() = english { shot("24-intro-en", settleMs = 400, before = {
        rule.onNodeWithText("Next ›").performClick(); repeat(16) { tick() }
    }) { pl.virtualexchange.ui.FirstLaunchIntro {} } }
}
