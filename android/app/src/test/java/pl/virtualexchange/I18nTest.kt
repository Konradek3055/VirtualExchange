package pl.virtualexchange

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import pl.virtualexchange.ui.I18n

/** Słownik interfejsu: dokładne teksty, wzorce z liczbami, zagnieżdżone fragmenty i tryb polski bez zmian. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class I18nTest {
    private val ctx get() = RuntimeEnvironment.getApplication()

    @Before fun english() { I18n.init(ctx); I18n.set(ctx, "en") }
    @After fun polish() { I18n.set(ctx, "pl") }

    @Test fun exactAndPatterns() {
        assertEquals("Cancel", I18n.tr("Anuluj"))
        assertEquals("Level 3 / 5", I18n.tr("Poziom 3 / 5"))
        assertEquals("Slots: 2 / 6 · Standard", I18n.tr("Miejsca: 2 / 6 · Standard"))
        assertEquals("You need 1 500,00 USD", I18n.tr("Potrzebujesz 1 500,00 USD"))
        // Wstawiony fragment też jest tłumaczony.
        assertEquals("The company needs 50 USD for: Steelworks (cash: 10 USD)", I18n.tr("Firma potrzebuje 50 USD na: Huta stali (kasa: 10 USD)"))
        // Elementy sklejane przez „ · ” i zdania opisu z serwera w środku dłuższego tekstu.
        assertEquals("Garage · power 0,19 USD/kWh", I18n.tr("Garaż · prąd 0,19 USD/kWh"))
        assertEquals("Mines VXC best (4,64 W per 1 MH/s). At your power price (0,19 USD/kWh) a profit of about 2,29 USD per game day, payback after ~85 days.",
            I18n.tr("Najlepiej kopie VXC (4,64 W na 1 MH/s). Przy Twoim prądzie (0,19 USD/kWh) zysk ok. 2,29 USD na dobę gry, zwrot po ~85 dniach."))
        // Laboratorium AI: jednostki w środku wzorców i komunikaty serwera.
        assertEquals("1.3B parameters · 26B tokens · started day 3, 12:00", I18n.tr("1.3 mld parametrów · 26 mld tokenów · start dzień 3, 12:00"))
        assertEquals("Last hour: 4.2% market share, 1.5B tokens, 12.00 USD", I18n.tr("Ostatnia godzina: udział w rynku 4.2%, 1.5 mld tokenów, 12.00 USD"))
        assertEquals("8 slots · 6000 W power supply · NVLink", I18n.tr("8 gniazd · zasilacz 6000 W · NVLink"))
        assertEquals("Not enough card memory: the model needs 140 GB, the cluster has 48 GB.", I18n.tr("Za mało pamięci kart: model potrzebuje 140 GB, klaster ma 48 GB."))
        assertEquals("Share: chat 4.2%, code 10.1%, business 0.5%", I18n.tr("Udział: czat 4.2%, kod 10.1%, biznes 0.5%"))
        assertEquals("AI workstation (4× PCIe) #3", I18n.tr("Stacja robocza AI (4× PCIe) #3"))
        assertEquals("CPU: 2× 96 cores", I18n.tr("Procesor: 2× 96 rdzeni"))
        // Nieznany tekst zostaje bez zmian.
        assertEquals("BTC/USD", I18n.tr("BTC/USD"))
        assertEquals("", I18n.tr(""))
    }

    @Test fun numbersFollowLanguage() {
        assertEquals("1,234.50", pl.virtualexchange.ui.fmtUsd(1234.5))
        assertEquals("+1.25%", pl.virtualexchange.ui.fmtPct(1.25))
        assertEquals("1.5K", pl.virtualexchange.ui.fmtCompact(1500.0))
        assertEquals("0.00012345", pl.virtualexchange.ui.fmtQty("0.00012345"))
        I18n.set(ctx, "pl")
        assertEquals("1\u00A0234,50", pl.virtualexchange.ui.fmtUsd(1234.5))
        assertEquals("−1,25%", pl.virtualexchange.ui.fmtPct(-1.25))
        assertEquals("1,5 tys.", pl.virtualexchange.ui.fmtCompact(1500.0))
        assertEquals("2\u00A0500,5", pl.virtualexchange.ui.fmtQty("2500.5"))
    }

    @Test fun polishModeIsIdentity() {
        I18n.set(ctx, "pl")
        assertEquals("Anuluj", I18n.tr("Anuluj"))
        assertEquals("Poziom 3 / 5", I18n.tr("Poziom 3 / 5"))
    }
}
