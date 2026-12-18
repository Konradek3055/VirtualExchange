package pl.virtualexchange

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import pl.virtualexchange.data.Api
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import pl.virtualexchange.ui.FirstLaunchIntro
import pl.virtualexchange.ui.IntroPrefs
import pl.virtualexchange.ui.QuickSplash
import pl.virtualexchange.ui.InstrumentScreen
import pl.virtualexchange.ui.AdminScreen
import pl.virtualexchange.ui.ChangelogScreen
import pl.virtualexchange.ui.ChatScreen
import pl.virtualexchange.ui.DevScreen
import pl.virtualexchange.ui.GpuArcade
import pl.virtualexchange.ui.NotificationsScreen
import pl.virtualexchange.ui.ProfileScreen
import pl.virtualexchange.ui.MiningScreen
import pl.virtualexchange.ui.Store
import pl.virtualexchange.ui.Tv
import pl.virtualexchange.ui.TvBackHeader
import pl.virtualexchange.ui.TvBottomBar
import pl.virtualexchange.ui.TvCompanyTab
import pl.virtualexchange.ui.TvEconomyTab
import pl.virtualexchange.ui.TvHomeTab
import pl.virtualexchange.ui.TvMarketTab
import pl.virtualexchange.ui.TvMenuTab
import pl.virtualexchange.ui.TvPortfolioTab
import pl.virtualexchange.ui.TvTopBar
import pl.virtualexchange.ui.TvTradeTab
import pl.virtualexchange.ui.VeTheme

class MainActivity : ComponentActivity() {
    override fun onStop() {
        super.onStop()
        // Gra offline zapisana przy każdym zejściu w tło; w tle bez odpytywania serwera i bez gniazda (bateria).
        Api.onBackground()
    }

    override fun onStart() {
        super.onStart()
        Api.onForeground()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Api.init(applicationContext)
        val appAssets = applicationContext.assets
        pl.virtualexchange.local.StudioAi.readTemplate = { n ->
            try { appAssets.open("vx/szablony/$n").bufferedReader(Charsets.UTF_8).use { it.readText() } } catch (_: Exception) { null }
        }
        pl.virtualexchange.ui.I18n.init(applicationContext)
        val firstLaunch = !IntroPrefs.seen(applicationContext)
        setContent {
            VeTheme {
                var intro by remember { mutableStateOf(if (firstLaunch) 2 else 1) }
                // Który ekran pokazujemy (także podczas znikania): pełne wprowadzenie czy krótki start.
                var full by remember { mutableStateOf(firstLaunch) }
                Box(Modifier.fillMaxSize().background(Tv.Bg)) {
                    ExchangeApp(onReplayIntro = { full = true; intro = 2 })
                    AnimatedVisibility(intro != 0, enter = fadeIn(tween(250)), exit = fadeOut(tween(350))) {
                        if (full) FirstLaunchIntro {
                            IntroPrefs.markSeen(applicationContext); intro = 0
                        } else QuickSplash { intro = 0 }
                    }
                }
            }
        }
    }
}

/** Sekcje dolnej nawigacji. */
private object Tab {
    const val HOME = 0
    const val MARKETS = 1
    const val TRADE = 2
    const val MINING = 3
    const val FIRMS = 4
    const val WALLET = 5
}

/** Ekrany otwierane nad sekcją (z przyciskiem wstecz). */
private enum class Overlay { INSTRUMENT, SETTINGS, ECONOMY, CHAT, NOTIFICATIONS, PROFILE, CHANGELOG, ADMIN, DEV, ARCADE, STUDIO, VXENGINE }

@Composable
fun ExchangeApp(onReplayIntro: () -> Unit = {}) {
    val store = remember { Store() }
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(Tab.HOME) }
    var overlay by remember { mutableStateOf<Overlay?>(null) }
    var profileOf by remember { mutableStateOf<String?>(null) }
    fun open(name: String) {
        overlay = when (name) {
            "chat" -> Overlay.CHAT; "notifications" -> Overlay.NOTIFICATIONS; "profile" -> { profileOf = null; Overlay.PROFILE }
            "changelog" -> Overlay.CHANGELOG; "admin" -> Overlay.ADMIN; "dev" -> Overlay.DEV; "studio" -> Overlay.STUDIO; "vx" -> Overlay.VXENGINE
            "intro" -> { onReplayIntro(); overlay }
            else -> null
        }
    }

    // Jedna pętla odświeżania (planista decyduje co i kiedy), sygnały rynku tylko ją informują.
    LaunchedEffect(Unit) { store.runRefreshLoop() }
    LaunchedEffect(store.selected) { Api.connect(store.selected) }
    LaunchedEffect(Unit) {
        Api.ticks.collect { store.onSignal(it) }
    }
    // Tryb online: serwer z listy (albo wpisany ręcznie) ustalamy przy starcie, a po błędach sieci szukamy go
    // od nowa – po zmianie adresu serwera gracz nie musi nic wpisywać ani instalować nowego APK.
    // Nowa wersja aplikacji z GitHuba (co najwyżej co 6 h, działa też offline, gdy jest internet).
    LaunchedEffect(Unit) {
        Api.latestRelease()?.takeIf { pl.virtualexchange.data.UpdateCheck.newer(it.version, pl.virtualexchange.ui.APP_VERSION) }
            ?.let { store.update = it }
    }
    LaunchedEffect(Unit) {
        if (!Api.offline && Api.ensureServer()) store.refreshAll()
        while (true) {
            kotlinx.coroutines.delay(10_000)
            if (!Api.inForeground) continue
            if (Api.shouldRecheckServer() && Api.ensureServer(force = true)) {
                Api.connect(store.selected)
                store.refreshAll()
            }
        }
    }
    DisposableEffect(Unit) { onDispose { Api.disconnect(); Api.pauseBots() } }

    BackHandler(enabled = overlay != null || tab != Tab.HOME) {
        if (overlay in setOf(Overlay.ECONOMY, Overlay.ADMIN, Overlay.DEV, Overlay.CHANGELOG)) overlay = Overlay.SETTINGS
        else if (overlay == Overlay.ARCADE) overlay = Overlay.DEV
        else if (overlay != null) overlay = null
        else tab = Tab.HOME
    }
    val openInstrument = { overlay = Overlay.INSTRUMENT }

    Scaffold(
        containerColor = Tv.Bg,
        topBar = {
            if (overlay == null && tab == Tab.HOME) {
                TvTopBar(
                    store.status,
                    onRefresh = { scope.launch { store.refreshAll() } },
                    onMenu = { overlay = Overlay.SETTINGS },
                    onSearch = { tab = Tab.MARKETS },
                    unread = store.unread,
                    onChat = { overlay = Overlay.CHAT },
                    onBell = { overlay = Overlay.NOTIFICATIONS },
                )
            }
        },
        bottomBar = {
            if (overlay != Overlay.INSTRUMENT && overlay != Overlay.CHAT && overlay != Overlay.ARCADE && overlay != Overlay.VXENGINE) TvBottomBar(tab) { tab = it; overlay = null }
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize().background(Tv.Bg)) {
          // Przejścia: ekran nakładki wjeżdża z prawej, powrót odjeżdża w prawo, zakładki przenikają się.
          AnimatedContent(
            targetState = overlay to tab,
            transitionSpec = {
                val from = if (initialState.first == null) 0 else 1
                val to = if (targetState.first == null) 0 else 1
                when {
                    to > from -> (slideInHorizontally(tween(260)) { it / 5 } + fadeIn(tween(220))) togetherWith fadeOut(tween(160))
                    to < from -> fadeIn(tween(220)) togetherWith (slideOutHorizontally(tween(240)) { it / 5 } + fadeOut(tween(200)))
                    else -> (fadeIn(tween(220, delayMillis = 60)) + scaleIn(tween(260), initialScale = 0.985f)) togetherWith fadeOut(tween(140))
                }
            },
            label = "ekran",
          ) { (ov, tb) ->
            when (ov) {
                Overlay.INSTRUMENT -> InstrumentScreen(
                    store,
                    onBack = { overlay = null },
                    onTrade = { side -> store.tradeSide = side; overlay = null; tab = Tab.TRADE },
                )
                Overlay.SETTINGS -> Column {
                    TvBackHeader("Ustawienia", onBack = { overlay = null })
                    TvMenuTab(store, scope, onEconomy = { overlay = Overlay.ECONOMY }, onOpen = { open(it) })
                }
                Overlay.CHAT -> Column {
                    TvBackHeader("Czat graczy", onBack = { overlay = null })
                    ChatScreen(store) { name -> profileOf = name; overlay = Overlay.PROFILE }
                }
                Overlay.NOTIFICATIONS -> Column {
                    TvBackHeader("Powiadomienia", onBack = { overlay = null })
                    NotificationsScreen(store)
                }
                Overlay.PROFILE -> Column {
                    TvBackHeader(profileOf ?: "Mój profil", onBack = { overlay = null })
                    ProfileScreen(store, profileOf)
                }
                Overlay.CHANGELOG -> Column {
                    TvBackHeader("Co nowego", onBack = { overlay = Overlay.SETTINGS })
                    ChangelogScreen(store)
                }
                Overlay.ADMIN -> Column {
                    TvBackHeader("Panel administratora", onBack = { overlay = Overlay.SETTINGS })
                    AdminScreen(store)
                }
                Overlay.DEV -> Column {
                    TvBackHeader("Panel diagnostyczny", onBack = { overlay = Overlay.SETTINGS })
                    DevScreen(store, onArcade = { overlay = Overlay.ARCADE }, onAdmin = { overlay = Overlay.ADMIN })
                }
                Overlay.VXENGINE -> Column {
                    TvBackHeader("Silnik gier VX", onBack = { overlay = null })
                    pl.virtualexchange.vxengine.VxEditor()
                }
                Overlay.STUDIO -> Column {
                    TvBackHeader("Studio gier i animacji", onBack = { overlay = null })
                    pl.virtualexchange.ui.StudioScreen(store)
                }
                Overlay.ARCADE -> GpuArcade(listOf("NX 4090", "NX 3070"), 197.0, 460.0) { overlay = Overlay.DEV }
                Overlay.ECONOMY -> Column {
                    TvBackHeader("Gospodarka serwera", onBack = { overlay = Overlay.SETTINGS })
                    TvEconomyTab(store, scope)
                }
                null -> when (tb) {
                    Tab.HOME -> TvHomeTab(
                        store,
                        onMarket = { tab = Tab.MARKETS },
                        onOpen = openInstrument,
                        onTrade = { tab = Tab.TRADE },
                        onPortfolio = { tab = Tab.WALLET },
                        onCompanies = { tab = Tab.FIRMS },
                        onSettings = { overlay = Overlay.SETTINGS },
                        onMining = { tab = Tab.MINING },
                        onGo = { target ->
                            when (target) {
                                "trade" -> tab = Tab.TRADE; "mining" -> tab = Tab.MINING; "firms" -> tab = Tab.FIRMS
                                else -> open(target)
                            }
                        },
                    )
                    Tab.MARKETS -> TvMarketTab(store, onOpen = openInstrument)
                    Tab.TRADE -> TvTradeTab(store, scope, onChart = openInstrument)
                    Tab.MINING -> MiningScreen(store, onTrade = { symbol ->
                        store.selected = symbol; store.tradeSide = "sell"; tab = Tab.TRADE
                    })
                    Tab.FIRMS -> TvCompanyTab(store, scope, onStudio = { overlay = Overlay.STUDIO })
                    else -> TvPortfolioTab(
                        store, scope,
                        onOpen = openInstrument,
                        onTrade = { tab = Tab.TRADE },
                        onCompanies = { tab = Tab.FIRMS },
                    )
                }
            }
          }
        }
    }
}
