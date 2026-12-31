package net.felicianoej.kybercall.ui.theme

import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.felicianoej.kybercall.R

val KybercallObsidian = Color(0xFF0A0F14)
val KybercallSurface = Color(0xFF121A22)
val KybercallSurfaceVariant = Color(0xFF1B2632)
val KybercallOutline = Color(0xFF2D3E4E)

val KybercallEmerald = Color(0xFF2CE5A7)
val KybercallEmeraldDark = Color(0xFF083928)
val KybercallCyan = Color(0xFF56CCF2)
val KybercallAmber = Color(0xFFF5B74C)
val KybercallCrimson = Color(0xFFFF5A67)
val KybercallTextPrimary = Color(0xFFEDF3F8)
val KybercallTextSecondary = Color(0xFF98A9B8)

data class KybercallGlassStyle(
    val enabled: Boolean,
    val isLight: Boolean,
    val isPitchBlackOled: Boolean,
    val fill: Color,
    val elevatedFill: Color,
    val borderTop: Color,
    val borderBottom: Color,
    val sheenTop: Color,
    val barFill: Color,
)

val LocalKybercallThemeConfig = staticCompositionLocalOf { KybercallThemeConfig() }

val LocalKybercallGlassStyle = staticCompositionLocalOf {
    KybercallGlassStyle(
        enabled = true,
        isLight = false,
        isPitchBlackOled = false,
        fill = Color(0x6B121A23),
        elevatedFill = Color(0x941B2634),
        borderTop = Color(0x47FFFFFF),
        borderBottom = Color(0x332CE5A7),
        sheenTop = Color(0x1CFFFFFF),
        barFill = Color(0x990D141C),
    )
}

private val KybercallTypography = Typography(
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
fun KybercallTheme(
    config: KybercallThemeConfig = KybercallThemeConfig(),
    content: @Composable () -> Unit,
) {
    val tokens = remember(config) { KybercallThemePalette.resolve(config) }
    val colorScheme = remember(tokens) {
        if (tokens.isLight) {
            lightColorScheme(
                primary = Color(tokens.primaryArgb),
                onPrimary = Color(tokens.onPrimaryArgb),
                primaryContainer = Color(tokens.primaryContainerArgb),
                onPrimaryContainer = Color(tokens.onPrimaryContainerArgb),
                secondary = Color(tokens.secondaryArgb),
                onSecondary = Color(tokens.onSecondaryArgb),
                secondaryContainer = Color(tokens.secondaryContainerArgb),
                onSecondaryContainer = Color(tokens.onSecondaryContainerArgb),
                tertiary = KybercallAmber,
                onTertiary = Color.Black,
                background = Color(tokens.backgroundArgb),
                onBackground = Color(tokens.onBackgroundArgb),
                surface = Color(tokens.surfaceArgb),
                onSurface = Color(tokens.onSurfaceArgb),
                surfaceVariant = Color(tokens.surfaceVariantArgb),
                onSurfaceVariant = Color(tokens.onSurfaceVariantArgb),
                outline = Color(tokens.outlineArgb),
                error = Color(0xFFDC2626),
                onError = Color.White,
                errorContainer = Color(0xFFFEE2E2),
                onErrorContainer = Color(0xFF7F1D1D),
            )
        } else if (tokens.isPitchBlackOled) {
            darkColorScheme(
                primary = Color(tokens.primaryArgb),
                onPrimary = Color(tokens.onPrimaryArgb),
                primaryContainer = Color(tokens.primaryContainerArgb),
                onPrimaryContainer = Color(tokens.onPrimaryContainerArgb),
                secondary = Color(tokens.secondaryArgb),
                onSecondary = Color(tokens.onSecondaryArgb),
                secondaryContainer = Color(tokens.secondaryContainerArgb),
                onSecondaryContainer = Color(tokens.onSecondaryContainerArgb),
                tertiary = KybercallAmber,
                onTertiary = Color.Black,
                background = Color.Black,
                onBackground = Color(tokens.onBackgroundArgb),
                surface = Color.Black,
                onSurface = Color(tokens.onSurfaceArgb),
                surfaceVariant = Color(tokens.surfaceVariantArgb),
                onSurfaceVariant = Color(tokens.onSurfaceVariantArgb),
                surfaceDim = Color.Black,
                surfaceBright = Color(0xFF0E1218),
                surfaceContainerLowest = Color.Black,
                surfaceContainerLow = Color.Black,
                surfaceContainer = Color.Black,
                surfaceContainerHigh = Color(0xFF0A0D12),
                surfaceContainerHighest = Color(0xFF141920),
                outline = Color(tokens.outlineArgb),
                outlineVariant = Color(0xFF2D3642),
                error = KybercallCrimson,
                onError = Color.White,
                errorContainer = Color(0xFF2B0A0F),
                onErrorContainer = Color(0xFFFFB3B9),
            )
        } else {
            darkColorScheme(
                primary = Color(tokens.primaryArgb),
                onPrimary = Color(tokens.onPrimaryArgb),
                primaryContainer = Color(tokens.primaryContainerArgb),
                onPrimaryContainer = Color(tokens.onPrimaryContainerArgb),
                secondary = Color(tokens.secondaryArgb),
                onSecondary = Color(tokens.onSecondaryArgb),
                secondaryContainer = Color(tokens.secondaryContainerArgb),
                onSecondaryContainer = Color(tokens.onSecondaryContainerArgb),
                tertiary = KybercallAmber,
                onTertiary = KybercallObsidian,
                background = Color(tokens.backgroundArgb),
                onBackground = Color(tokens.onBackgroundArgb),
                surface = Color(tokens.surfaceArgb),
                onSurface = Color(tokens.onSurfaceArgb),
                surfaceVariant = Color(tokens.surfaceVariantArgb),
                onSurfaceVariant = Color(tokens.onSurfaceVariantArgb),
                outline = Color(tokens.outlineArgb),
                error = KybercallCrimson,
                onError = Color.White,
                errorContainer = Color(0xFF471219),
                onErrorContainer = Color(0xFFFFB3B9),
            )
        }
    }

    val glassStyle = remember(config, tokens) {
        val barAlpha = if (config.glassEnabled) {
            (config.glassOpacity + 0.18f).coerceIn(0.38f, 0.90f)
        } else {
            0.96f
        }
        KybercallGlassStyle(
            enabled = config.glassEnabled,
            isLight = tokens.isLight,
            isPitchBlackOled = tokens.isPitchBlackOled,
            fill = Color(tokens.glassFillArgb),
            elevatedFill = Color(tokens.glassElevatedFillArgb),
            borderTop = Color(tokens.glassBorderTopArgb),
            borderBottom = Color(tokens.glassBorderBottomArgb),
            sheenTop = Color(tokens.glassSheenTopArgb),
            barFill = if (tokens.isPitchBlackOled) Color.Black else Color(tokens.surfaceArgb).copy(alpha = barAlpha),
        )
    }

    CompositionLocalProvider(
        LocalKybercallThemeConfig provides config,
        LocalKybercallGlassStyle provides glassStyle,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = KybercallTypography,
        ) {
            CompositionLocalProvider(
                LocalContentColor provides colorScheme.onBackground,
                content = content
            )
        }
    }
}

/**
 * Applies modern frosted "Liquid Glass" styling (translucent fill, luminous top specular sheen,
 * and directional gradient glass border) when glass mode is enabled, crisp Material surface
 * styling when disabled, or pure `#000000` energy-saving interiors with high-contrast gray/accent
 * outlines when OLED Pitch-Black mode is active.
 */
fun Modifier.kybercallGlass(
    shape: Shape = RoundedCornerShape(20.dp),
    elevated: Boolean = false,
    accentTint: Color? = null,
    borderWidth: Dp = 1.dp,
): Modifier = composed {
    val glass = LocalKybercallGlassStyle.current
    val cs = MaterialTheme.colorScheme

    if (glass.isPitchBlackOled) {
        val outlineBrush = if (accentTint != null) {
            Brush.linearGradient(
                colors = listOf(
                    accentTint.copy(alpha = 0.86f),
                    accentTint.copy(alpha = 0.52f),
                )
            )
        } else {
            Brush.linearGradient(
                colors = listOf(
                    if (elevated) glass.borderTop else glass.borderTop.copy(alpha = 0.88f),
                    glass.borderBottom,
                )
            )
        }
        return@composed this
            .clip(shape)
            .background(Color.Black)
            .border(width = borderWidth, brush = outlineBrush, shape = shape)
    }

    if (!glass.enabled) {
        val base = when {
            accentTint != null -> accentTint.copy(alpha = if (glass.isLight) 0.16f else 0.24f)
            elevated -> cs.surfaceVariant
            else -> cs.surface
        }
        return@composed this
            .clip(shape)
            .background(base)
            .border(borderWidth, cs.outline.copy(alpha = 0.45f), shape)
    }

    val baseFill = if (elevated) glass.elevatedFill else glass.fill
    val tintedFill = if (accentTint != null) {
        val tintAlpha = if (glass.isLight) 0.16f else 0.20f
        Color(
            red = baseFill.red * (1f - tintAlpha) + accentTint.red * tintAlpha,
            green = baseFill.green * (1f - tintAlpha) + accentTint.green * tintAlpha,
            blue = baseFill.blue * (1f - tintAlpha) + accentTint.blue * tintAlpha,
            alpha = (baseFill.alpha + 0.08f).coerceIn(0.24f, 0.94f)
        )
    } else {
        baseFill
    }

    val sheenBrush = Brush.verticalGradient(
        colors = listOf(glass.sheenTop, Color.Transparent)
    )
    val rimBrush = Brush.linearGradient(
        colors = listOf(
            glass.borderTop,
            glass.borderTop.copy(alpha = glass.borderTop.alpha * 0.35f),
            accentTint?.copy(alpha = 0.34f) ?: glass.borderBottom,
        )
    )

    this
        .clip(shape)
        .background(tintedFill)
        .background(sheenBrush)
        .border(width = borderWidth, brush = rimBrush, shape = shape)
}

@Composable
fun KybercallGlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(20.dp),
    elevated: Boolean = false,
    accentTint: Color? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    CompositionLocalProvider(
        LocalContentColor provides MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = modifier.kybercallGlass(
                shape = shape,
                elevated = elevated,
                accentTint = accentTint,
            ),
            content = content
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun kybercallGlassTopBarColors(): TopAppBarColors {
    val glass = LocalKybercallGlassStyle.current
    val cs = MaterialTheme.colorScheme
    val barColor = when {
        glass.isPitchBlackOled -> Color.Black
        glass.enabled -> glass.barFill
        else -> cs.surface
    }
    return TopAppBarDefaults.topAppBarColors(
        containerColor = barColor,
        scrolledContainerColor = barColor,
        titleContentColor = cs.onSurface,
        navigationIconContentColor = cs.onSurface,
        actionIconContentColor = cs.onSurface,
    )
}

/**
 * Full-bleed live backdrop rendered underneath the entire Kybercall app.
 * Supports custom user gallery photos (with Android 12+ hardware [Modifier.blur] and dim scrim)
 * as well as procedural multi-orb Aurora glass meshes that shine softly through frosted UI panels.
 * When OLED Pitch-Black Energy Saver is active, renders pure `#000000` with zero lit background pixels.
 */
@Composable
fun KybercallBackdropBox(
    config: KybercallThemeConfig,
    wallpaperBitmap: ImageBitmap?,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val isLight = config.surfaceMode == SurfaceMode.LIGHT
    val blurModifier = if (
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        config.wallpaperBlurDp > 0.5f
    ) {
        Modifier.blur(config.wallpaperBlurDp.dp)
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(if (config.isPitchBlackOled) Color.Black else cs.background)
    ) {
        if (!config.isPitchBlackOled) {
            if (config.backdropPreset == BackdropPreset.CUSTOM_IMAGE && wallpaperBitmap != null) {
                Image(
                    bitmap = wallpaperBitmap,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .then(blurModifier)
                )
                // Adaptive readability scrim over custom photos
                val scrimBase = if (isLight) Color(0xFFF8FAFC) else Color(0xFF060A0F)
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(scrimBase.copy(alpha = config.wallpaperDimAlpha))
                )
            } else if (config.backdropPreset != BackdropPreset.SOLID) {
                AuroraMeshBackdrop(
                    preset = config.backdropPreset,
                    isLight = isLight,
                    accentPrimary = cs.primary,
                    accentSecondary = cs.secondary,
                    dimAlpha = config.wallpaperDimAlpha,
                )
            }
        }

        content()
    }
}

@Composable
private fun AuroraMeshBackdrop(
    preset: BackdropPreset,
    isLight: Boolean,
    accentPrimary: Color,
    accentSecondary: Color,
    dimAlpha: Float,
) {
    val (orb1, orb2, orb3) = when (preset) {
        BackdropPreset.AURORA_EMERALD -> Triple(
            Color(0xFF10B981),
            Color(0xFF0EA5E9),
            Color(0xFF6366F1),
        )
        BackdropPreset.NEBULA_VIOLET -> Triple(
            Color(0xFFA855F7),
            Color(0xFFEC4899),
            Color(0xFF3B82F6),
        )
        BackdropPreset.OCEAN_DEEP -> Triple(
            Color(0xFF0284C7),
            Color(0xFF14B8A6),
            Color(0xFF1D4ED8),
        )
        BackdropPreset.SUNSET_DUSK -> Triple(
            Color(0xFFF97316),
            Color(0xFFF43F5E),
            Color(0xFF8B5CF6),
        )
        BackdropPreset.MIDNIGHT_MESH -> Triple(
            accentPrimary,
            accentSecondary,
            Color(0xFF334155),
        )
        BackdropPreset.SOLID, BackdropPreset.CUSTOM_IMAGE -> Triple(
            accentPrimary,
            accentSecondary,
            accentPrimary,
        )
    }

    val intensity = ((if (isLight) 0.34f else 0.42f) * (1f - dimAlpha * 0.55f)).coerceIn(0.10f, 0.55f)

    Canvas(modifier = Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val rLarge = maxOf(w, h) * 0.72f

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(orb1.copy(alpha = intensity), Color.Transparent),
                center = Offset(w * 0.16f, h * 0.14f),
                radius = rLarge,
            ),
            radius = rLarge,
            center = Offset(w * 0.16f, h * 0.14f),
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(orb2.copy(alpha = intensity * 0.92f), Color.Transparent),
                center = Offset(w * 0.88f, h * 0.46f),
                radius = rLarge * 0.9f,
            ),
            radius = rLarge * 0.9f,
            center = Offset(w * 0.88f, h * 0.46f),
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(orb3.copy(alpha = intensity * 0.85f), Color.Transparent),
                center = Offset(w * 0.28f, h * 0.88f),
                radius = rLarge * 0.95f,
            ),
            radius = rLarge * 0.95f,
            center = Offset(w * 0.28f, h * 0.88f),
        )
    }
}

/**
 * Renders the vector Kybercall Quantum Hex Call mark clipped to a rounded squircle with a crisp
 * glass rim so brand headers stay razor-sharp at every density and theme mode.
 */
@Composable
fun KybercallLogoBadge(
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    contentDescription: String? = "Kybercall",
) {
    val shape = RoundedCornerShape(percent = 24)
    val glass = LocalKybercallGlassStyle.current
    val rimColor = if (glass.isLight) Color(0x2E0F172A) else Color(0x3DFFFFFF)
    Image(
        painter = painterResource(id = R.drawable.ic_kybercall_launcher),
        contentDescription = contentDescription,
        contentScale = ContentScale.Crop,
        modifier = modifier
            .size(size)
            .clip(shape)
            .border(width = 1.dp, color = rimColor, shape = shape)
    )
}

