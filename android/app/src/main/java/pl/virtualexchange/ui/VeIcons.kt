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

    fun of(key: String?): ImageVector = map[key?.trim()?.removeSuffix("️")] ?: Icons.Outlined.Category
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
