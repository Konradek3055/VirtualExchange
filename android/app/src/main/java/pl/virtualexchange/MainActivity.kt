package pl.virtualexchange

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
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import pl.virtualexchange.ui.FirstLaunchIntro
import pl.virtualexchange.ui.IntroPrefs
import pl.virtualexchange.ui.QuickSplash
import pl.virtualexchange.ui.InstrumentScreen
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
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Api.init(applicationContext)
        val firstLaunch = !IntroPrefs.seen(applicationContext)
        setContent {
            VeTheme {
                var intro by remember { mutableStateOf(if (firstLaunch) 2 else 1) }
                Box(Modifier.fillMaxSize().background(Tv.Bg)) {
                    ExchangeApp()
                    AnimatedVisibility(intro != 0, enter = EnterTransition.None, exit = fadeOut(tween(350))) {
                        if (intro == 2 || (intro == 0 && firstLaunch)) FirstLaunchIntro {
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
private enum class Overlay { INSTRUMENT, SETTINGS, ECONOMY }

@Composable
fun ExchangeApp() {
    val store = remember { Store() }
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(Tab.HOME) }
    var overlay by remember { mutableStateOf<Overlay?>(null) }

    LaunchedEffect(Unit) {
        while (true) {
            store.refreshAll()
            delay(5000)
        }
    }
    LaunchedEffect(store.selected) { Api.connect(store.selected) }
    LaunchedEffect(Unit) {
        Api.ticks.collect { store.refreshLive() }
    }
    DisposableEffect(Unit) { onDispose { Api.disconnect(); Api.pauseBots() } }

    BackHandler(enabled = overlay != null || tab != Tab.HOME) {
        if (overlay == Overlay.ECONOMY) overlay = Overlay.SETTINGS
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
                )
            }
        },
        bottomBar = {
            if (overlay != Overlay.INSTRUMENT) TvBottomBar(tab) { tab = it; overlay = null }
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize().background(Tv.Bg)) {
            when (overlay) {
                Overlay.INSTRUMENT -> InstrumentScreen(
                    store,
                    onBack = { overlay = null },
                    onTrade = { side -> store.tradeSide = side; overlay = null; tab = Tab.TRADE },
                )
                Overlay.SETTINGS -> Column {
                    TvBackHeader("Ustawienia", onBack = { overlay = null })
                    TvMenuTab(store, scope, onEconomy = { overlay = Overlay.ECONOMY })
                }
                Overlay.ECONOMY -> Column {
                    TvBackHeader("Gospodarka serwera", onBack = { overlay = Overlay.SETTINGS })
                    TvEconomyTab(store, scope)
                }
                null -> when (tab) {
                    Tab.HOME -> TvHomeTab(
                        store,
                        onMarket = { tab = Tab.MARKETS },
                        onOpen = openInstrument,
                        onTrade = { tab = Tab.TRADE },
                        onPortfolio = { tab = Tab.WALLET },
                        onCompanies = { tab = Tab.FIRMS },
                        onSettings = { overlay = Overlay.SETTINGS },
                        onMining = { tab = Tab.MINING },
                    )
                    Tab.MARKETS -> TvMarketTab(store, onOpen = openInstrument)
                    Tab.TRADE -> TvTradeTab(store, scope, onChart = openInstrument)
                    Tab.MINING -> MiningScreen(store, onTrade = { symbol ->
                        store.selected = symbol; store.tradeSide = "sell"; tab = Tab.TRADE
                    })
                    Tab.FIRMS -> TvCompanyTab(store, scope)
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
