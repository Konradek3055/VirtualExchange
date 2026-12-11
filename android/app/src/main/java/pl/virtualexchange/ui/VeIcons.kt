package pl.virtualexchange.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Silnik opisuje zakłady i technologie krótkim znakiem (historycznie emoji).
 * Interfejs zamienia go na wektorową ikonę, żeby wyglądało spójnie na każdym telefonie.
 */
object VeIcons {
    private val map: Map<String, ImageVector> = mapOf(
        "☎" to Icons.Outlined.SupportAgent,
        "♨" to Icons.Outlined.Whatshot,
        "⚖" to Icons.Outlined.Gavel,
        "⚙" to Icons.Outlined.PrecisionManufacturing,
        "⚡" to Icons.Outlined.Bolt,
        "⛏" to Icons.Outlined.Hardware,
        "⛽" to Icons.Outlined.LocalGasStation,
        "✅" to Icons.Outlined.Verified,
        "❄" to Icons.Outlined.AcUnit,
        "🌐" to Icons.Outlined.Public,
        "🌱" to Icons.Outlined.Spa,
        "🌾" to Icons.Outlined.Agriculture,
        "🌿" to Icons.Outlined.EnergySavingsLeaf,
        "🍽" to Icons.Outlined.LunchDining,
        "🏗" to Icons.Outlined.Construction,
        "🏢" to Icons.Outlined.Apartment,
        "🏪" to Icons.Outlined.Storefront,
        "🏭" to Icons.Outlined.Factory,
        "🏷" to Icons.Outlined.Sell,
        "👥" to Icons.Outlined.Groups,
        "💡" to Icons.Outlined.Lightbulb,
        "💳" to Icons.Outlined.CreditCard,
        "💻" to Icons.Outlined.Computer,
        "💼" to Icons.Outlined.BusinessCenter,
        "📈" to Icons.AutoMirrored.Outlined.TrendingUp,
        "📊" to Icons.Outlined.Insights,
        "📋" to Icons.AutoMirrored.Outlined.Assignment,
        "📣" to Icons.Outlined.Campaign,
        "📦" to Icons.Outlined.Inventory,
        "📱" to Icons.Outlined.PhoneAndroid,
        "📺" to Icons.Outlined.Tv,
        "🔥" to Icons.Outlined.LocalFireDepartment,
        "🔬" to Icons.Outlined.Biotech,
        "🖥" to Icons.Outlined.Monitor,
        "🚚" to Icons.Outlined.LocalShipping,
        "🚜" to Icons.Outlined.Agriculture,
        "🛍" to Icons.Outlined.ShoppingBag,
        "🛒" to Icons.Outlined.ShoppingCart,
        "🛢" to Icons.Outlined.OilBarrel,
        "🤖" to Icons.Outlined.SmartToy,
        "🤝" to Icons.Outlined.Handshake,
        "🥫" to Icons.Outlined.Kitchen,
        "🦾" to Icons.Outlined.PrecisionManufacturing,
        "🧠" to Icons.Outlined.Psychology,
        "🧪" to Icons.Outlined.Science,
        "🧾" to Icons.AutoMirrored.Outlined.ReceiptLong,
        "💎" to Icons.Outlined.Diamond,
        "🔒" to Icons.Outlined.Lock,
    )

    /** Nazwy ikon Material używane wprost w drzewach rozwoju. */
    private val named: Map<String, ImageVector> = mapOf(
        "Campaign" to Icons.Outlined.Campaign,
        "Gavel" to Icons.Outlined.Gavel,
        "Speed" to Icons.Outlined.Speed,
        "LocalShipping" to Icons.Outlined.LocalShipping,
        "QueryStats" to Icons.Outlined.QueryStats,
        "Science" to Icons.Outlined.Science,
        "Inventory" to Icons.Outlined.Inventory,
        "WorkspacePremium" to Icons.Outlined.WorkspacePremium,
        "School" to Icons.Outlined.School,
        "Policy" to Icons.Outlined.Policy,
        "SmartToy" to Icons.Outlined.SmartToy,
        "Eco" to Icons.Outlined.Eco,
        "AccountBalance" to Icons.Outlined.AccountBalance,
        "Public" to Icons.Outlined.Public,
        "Water" to Icons.Outlined.Water,
        "Grass" to Icons.Outlined.Grass,
        "Park" to Icons.Outlined.Park,
        "HealthAndSafety" to Icons.Outlined.HealthAndSafety,
        "Satellite" to Icons.Outlined.Satellite,
        "Recycling" to Icons.Outlined.Recycling,
        "Flight" to Icons.Outlined.Flight,
        "Warehouse" to Icons.Outlined.Warehouse,
        "Storefront" to Icons.Outlined.Storefront,
        "Agriculture" to Icons.Outlined.Agriculture,
        "EmojiEvents" to Icons.Outlined.EmojiEvents,
        "Landscape" to Icons.Outlined.Landscape,
        "Terrain" to Icons.Outlined.Terrain,
        "Diamond" to Icons.Outlined.Diamond,
        "Train" to Icons.Outlined.Train,
        "GasMeter" to Icons.Outlined.GasMeter,
        "ElectricalServices" to Icons.Outlined.ElectricalServices,
        "PrecisionManufacturing" to Icons.Outlined.PrecisionManufacturing,
        "Hub" to Icons.Outlined.Hub,
        "Factory" to Icons.Outlined.Factory,
        "Terminal" to Icons.Outlined.Terminal,
        "Cloud" to Icons.Outlined.Cloud,
        "Security" to Icons.Outlined.Security,
        "SolarPower" to Icons.Outlined.SolarPower,
        "Token" to Icons.Outlined.Token,
        "Devices" to Icons.Outlined.Devices,
        "Psychology" to Icons.Outlined.Psychology,
        "DeveloperBoard" to Icons.Outlined.DeveloperBoard,
        "Language" to Icons.Outlined.Language,
        "Brush" to Icons.Outlined.Brush,
        "Autorenew" to Icons.Outlined.Autorenew,
        "Wifi" to Icons.Outlined.Wifi,
        "Favorite" to Icons.Outlined.Favorite,
        "SupportAgent" to Icons.Outlined.SupportAgent,
        "Groups" to Icons.Outlined.Groups,
        "Dns" to Icons.Outlined.Dns,
        "Apartment" to Icons.Outlined.Apartment,
        "DeliveryDining" to Icons.Outlined.DeliveryDining,
        "Paid" to Icons.Outlined.Paid,
        "BusinessCenter" to Icons.Outlined.BusinessCenter,
        "Apps" to Icons.Outlined.Apps,
        "₿" to Icons.Outlined.CurrencyBitcoin,
        "▦" to Icons.Outlined.Memory,
    )

    fun of(key: String?): ImageVector {
        val k = key?.trim()?.removeSuffix("\uFE0F") ?: return Icons.Outlined.Category
        return map[k] ?: named[k] ?: Icons.Outlined.Category
    }
}

/** Ikona w zaokrąglonym kafelku z delikatnym tłem w kolorze akcentu. */
@Composable
fun VeGlyph(key: String?, tint: Color = Tv.Gold, size: Dp = 36.dp, modifier: Modifier = Modifier) {
    Box(
        modifier.size(size).background(tint.copy(alpha = 0.14f), RoundedCornerShape(size / 3.6f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(VeIcons.of(key), contentDescription = null, tint = tint, modifier = Modifier.size(size * 0.58f))
    }
}
