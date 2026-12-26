package org.scytale.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val ScytaleObsidian = Color(0xFF0A0F14)
val ScytaleSurface = Color(0xFF121A22)
val ScytaleSurfaceVariant = Color(0xFF1B2632)
val ScytaleOutline = Color(0xFF2D3E4E)

val ScytaleEmerald = Color(0xFF2CE5A7)
val ScytaleEmeraldDark = Color(0xFF083928)
val ScytaleCyan = Color(0xFF56CCF2)
val ScytaleAmber = Color(0xFFF5B74C)
val ScytaleCrimson = Color(0xFFFF5A67)
val ScytaleTextPrimary = Color(0xFFEDF3F8)
val ScytaleTextSecondary = Color(0xFF98A9B8)

private val ScytaleDarkColors = darkColorScheme(
    primary = ScytaleEmerald,
    onPrimary = ScytaleObsidian,
    primaryContainer = ScytaleEmeraldDark,
    onPrimaryContainer = ScytaleEmerald,
    secondary = ScytaleCyan,
    onSecondary = ScytaleObsidian,
    secondaryContainer = Color(0xFF123446),
    onSecondaryContainer = ScytaleCyan,
    tertiary = ScytaleAmber,
    onTertiary = ScytaleObsidian,
    background = ScytaleObsidian,
    onBackground = ScytaleTextPrimary,
    surface = ScytaleSurface,
    onSurface = ScytaleTextPrimary,
    surfaceVariant = ScytaleSurfaceVariant,
    onSurfaceVariant = ScytaleTextSecondary,
    outline = ScytaleOutline,
    error = ScytaleCrimson,
    onError = Color.White,
    errorContainer = Color(0xFF471219),
    onErrorContainer = Color(0xFFFFB3B9),
)

private val ScytaleTypography = Typography(
    headlineLarge = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 28.sp,
        lineHeight = 34.sp,
        letterSpacing = (-0.5).sp
    ),
    headlineSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.4.sp
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp
    ),
)

@Composable
fun ScytaleTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ScytaleDarkColors,
        typography = ScytaleTypography,
        content = content
    )
}
