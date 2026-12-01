package com.insav.app.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * INSAV 暗黑影院配色系统
 */
object InsavColors {
    val BgDeep = Color(0xFF09090E)
    val BgSurface = Color(0xFF12121B)
    val BgElevated = Color(0xFF1B1B27)
    val BgChip = Color(0xFF222232)
    val BorderSubtle = Color(0xFF28283A)
    val BorderHighlight = Color(0xFF393952)

    val Primary = Color(0xFFFF4D6D)
    val PrimaryDark = Color(0xFFD93654)
    val PrimaryGlow = Color(0xFFFF758F)
    val PrimarySoft = Color(0x28FF4D6D)

    val VipGold = Color(0xFFF5B749)
    val VipGoldBg = Color(0xCC1E180B)
    val SuccessGreen = Color(0xFF2EE59D)
    val WarningAmber = Color(0xFFFFA94D)
    val ErrorRed = Color(0xFFFF5C72)

    val TextPrimary = Color(0xFFF3F3F8)
    val TextSecondary = Color(0xFFA0A0B4)
    val TextMuted = Color(0xFF66667A)

    val PrimaryGradient = Brush.horizontalGradient(
        colors = listOf(Primary, PrimaryGlow),
    )

    val ScrimBottom = Brush.verticalGradient(
        colors = listOf(Color.Transparent, Color(0x6609090E), Color(0xE609090E)),
    )

    val ScrimTop = Brush.verticalGradient(
        colors = listOf(Color(0xCC09090E), Color.Transparent),
    )

    fun siteAccent(site: String): Color = when (site) {
        "supjav" -> Color(0xFFFF4D6D)
        "perverzija" -> Color(0xFFA855F7)
        "javhd" -> Color(0xFF38BDF8)
        "getav" -> Color(0xFF10B981)
        "all" -> Color(0xFFF59E0B)
        else -> Primary
    }

    fun siteDisplayName(site: String): String = when (site) {
        "supjav" -> "SupJav"
        "perverzija" -> "Perverzija"
        "javhd" -> "JavHD"
        "getav" -> "GetAV"
        "all" -> "全站聚合"
        else -> site
    }

    fun siteSubtitle(site: String): String = when (site) {
        "supjav" -> "日本 · 有码 / 无码"
        "perverzija" -> "欧美 · 片商 / 演员"
        "javhd" -> "日本 · 会员站"
        "getav" -> "日本 · 中字 / 无码 / 4K"
        "all" -> "四站并发搜索"
        else -> ""
    }
}

private val InsavDarkColorScheme = darkColorScheme(
    primary = InsavColors.Primary,
    onPrimary = Color.White,
    primaryContainer = InsavColors.PrimarySoft,
    onPrimaryContainer = InsavColors.PrimaryGlow,
    secondary = InsavColors.VipGold,
    onSecondary = Color.Black,
    background = InsavColors.BgDeep,
    onBackground = InsavColors.TextPrimary,
    surface = InsavColors.BgSurface,
    onSurface = InsavColors.TextPrimary,
    surfaceVariant = InsavColors.BgElevated,
    onSurfaceVariant = InsavColors.TextSecondary,
    outline = InsavColors.BorderSubtle,
    error = InsavColors.ErrorRed,
    onError = Color.White,
)

private val InsavTypography = Typography(
    headlineSmall = TextStyle(
        fontSize = 20.sp,
        lineHeight = 27.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.2).sp,
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    titleSmall = TextStyle(
        fontSize = 14.sp,
        lineHeight = 19.sp,
        fontWeight = FontWeight.Medium,
    ),
    bodyMedium = TextStyle(
        fontSize = 13.5.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
    ),
    bodySmall = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Normal,
    ),
    labelMedium = TextStyle(
        fontSize = 11.5.sp,
        lineHeight = 15.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    labelSmall = TextStyle(
        fontSize = 10.5.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.Medium,
    ),
)

private val InsavShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
)

@Composable
fun InsavTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = InsavDarkColorScheme,
        typography = InsavTypography,
        shapes = InsavShapes,
        content = content,
    )
}
