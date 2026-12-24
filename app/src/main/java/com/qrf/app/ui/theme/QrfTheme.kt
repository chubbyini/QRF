package com.qrf.app.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object QrfColors {
    val Background = Color(0xFF0B1020)
    val Surface = Color(0xFF161D33)
    val SurfaceElevated = Color(0xFF1F2947)
    val SurfacePressed = Color(0xFF263356)
    val Border = Color(0xFF273252)
    val TextPrimary = Color(0xFFEEF2FF)
    val TextSecondary = Color(0xFFA5B4CF)
    val AccentPrimary = Color(0xFF60A5FA)
    val AccentHealthy = Color(0xFF86EFAC)
    val AccentWarning = Color(0xFFFCD34D)
    val AccentDanger = Color(0xFFFCA5A5)
    val DangerSurface = Color(0xFF2C1924)
    val AccentPrimaryMuted = Color(0xFF1D3254)
    val AccentHealthyMuted = Color(0xFF142E29)
    val AccentWarningMuted = Color(0xFF2E2716)
}

val QrfCardRadius = 14.dp
val QrfCardShape = RoundedCornerShape(QrfCardRadius)

private val QrfDarkColorScheme = darkColorScheme(
    primary = QrfColors.AccentPrimary,
    onPrimary = QrfColors.Background,
    primaryContainer = QrfColors.AccentPrimaryMuted,
    onPrimaryContainer = QrfColors.TextPrimary,
    secondary = QrfColors.AccentHealthy,
    onSecondary = QrfColors.Background,
    secondaryContainer = QrfColors.AccentHealthyMuted,
    onSecondaryContainer = QrfColors.AccentHealthy,
    tertiary = QrfColors.AccentWarning,
    onTertiary = QrfColors.Background,
    background = QrfColors.Background,
    onBackground = QrfColors.TextPrimary,
    surface = QrfColors.Surface,
    onSurface = QrfColors.TextPrimary,
    surfaceVariant = QrfColors.SurfaceElevated,
    onSurfaceVariant = QrfColors.TextSecondary,
    outline = QrfColors.Border,
    outlineVariant = QrfColors.Border,
    error = QrfColors.AccentDanger,
    onError = QrfColors.Background,
    errorContainer = QrfColors.DangerSurface,
    onErrorContainer = QrfColors.AccentDanger
)

private val QrfShapes = Shapes(
    small = RoundedCornerShape(8.dp),
    medium = QrfCardShape,
    large = RoundedCornerShape(18.dp)
)

private val QrfTypography = Typography(
    headlineMedium = TextStyle(
        fontSize = 26.sp,
        lineHeight = 32.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.5).sp,
        color = QrfColors.TextPrimary
    ),
    titleLarge = TextStyle(
        fontSize = 20.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.2).sp,
        color = QrfColors.TextPrimary
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold,
        color = QrfColors.TextPrimary
    ),
    titleSmall = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold,
        color = QrfColors.TextPrimary
    ),
    bodyLarge = TextStyle(
        fontSize = 15.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Normal,
        color = QrfColors.TextPrimary
    ),
    bodyMedium = TextStyle(
        fontSize = 13.sp,
        lineHeight = 19.sp,
        fontWeight = FontWeight.Normal,
        color = QrfColors.TextSecondary
    ),
    labelLarge = TextStyle(
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.SemiBold,
        color = QrfColors.TextPrimary
    ),
    labelMedium = TextStyle(
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.3.sp,
        color = QrfColors.TextSecondary
    ),
    labelSmall = TextStyle(
        fontSize = 10.sp,
        lineHeight = 12.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.4.sp,
        color = QrfColors.TextSecondary
    )
)

@Composable
fun QrfTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = QrfDarkColorScheme,
        shapes = QrfShapes,
        typography = QrfTypography,
        content = content
    )
}
