package net.felicianoej.kybercall.ui.theme

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

enum class SurfaceMode(val label: String) {
    DARK("Dark"),
    OLED("OLED"),
    LIGHT("Light"),
}

enum class AccentPreset(
    val label: String,
    val primaryArgb: Long,
    val secondaryArgb: Long,
) {
    EMERALD("Emerald", 0xFF2CE5A7, 0xFF56CCF2),
    OCEAN("Ocean", 0xFF38BDF8, 0xFF818CF8),
    AMETHYST("Amethyst", 0xFFC084FC, 0xFFF472B6),
    SUNSET("Sunset", 0xFFFB923C, 0xFFF43F5E),
    ROSE("Rose", 0xFFFB7185, 0xFFFBBF24),
    LIME("Cyber Lime", 0xFFA3E635, 0xFF2DD4BF),
    MONOCHROME("Silver", 0xFFE2E8F0, 0xFF94A3B8),
    CUSTOM("Custom", 0xFF2CE5A7, 0xFF56CCF2),
}

enum class BackdropPreset(val label: String) {
    AURORA_EMERALD("Emerald Aurora"),
    NEBULA_VIOLET("Nebula Glass"),
    OCEAN_DEEP("Deep Ocean"),
    SUNSET_DUSK("Sunset Dusk"),
    MIDNIGHT_MESH("Midnight Silk"),
    SOLID("Solid"),
    CUSTOM_IMAGE("Custom Photo"),
}

data class KybercallThemeConfig(
    val surfaceMode: SurfaceMode = SurfaceMode.DARK,
    val oledPitchBlack: Boolean = true,
    val accentPreset: AccentPreset = AccentPreset.EMERALD,
    val customHueDegrees: Float = 160f,
    val glassEnabled: Boolean = true,
    val glassOpacity: Float = 0.42f,
    val backdropPreset: BackdropPreset = BackdropPreset.AURORA_EMERALD,
    val customWallpaperPath: String? = null,
    val wallpaperBlurDp: Float = 14f,
    val wallpaperDimAlpha: Float = 0.34f,
) {
    /**
     * True when OLED Pitch-Black Energy Saving mode is active: background, cards, bars, and chat
     * bubbles stay pure `#000000` (pixels physically off on OLED panels) with high-contrast white,
     * cool-gray, and accent outlines & typography.
     */
    val isPitchBlackOled: Boolean
        get() = surfaceMode == SurfaceMode.OLED && oledPitchBlack

    fun clamped(): KybercallThemeConfig = copy(
        customHueDegrees = ((customHueDegrees % 360f) + 360f) % 360f,
        glassOpacity = glassOpacity.coerceIn(0.15f, 0.85f),
        wallpaperBlurDp = wallpaperBlurDp.coerceIn(0f, 32f),
        wallpaperDimAlpha = wallpaperDimAlpha.coerceIn(0f, 0.75f),
    )
}

/**
 * Pure-Kotlin resolved palette tokens derived from [KybercallThemeConfig].
 * Kept Android-free so JVM unit tests can verify contrast, HSV math, and glass alpha bounds.
 */
data class ResolvedThemeTokens(
    val isLight: Boolean,
    val isPitchBlackOled: Boolean,
    val primaryArgb: Long,
    val onPrimaryArgb: Long,
    val primaryContainerArgb: Long,
    val onPrimaryContainerArgb: Long,
    val secondaryArgb: Long,
    val onSecondaryArgb: Long,
    val secondaryContainerArgb: Long,
    val onSecondaryContainerArgb: Long,
    val backgroundArgb: Long,
    val onBackgroundArgb: Long,
    val surfaceArgb: Long,
    val onSurfaceArgb: Long,
    val surfaceVariantArgb: Long,
    val onSurfaceVariantArgb: Long,
    val outlineArgb: Long,
    val glassFillArgb: Long,
    val glassElevatedFillArgb: Long,
    val glassBorderTopArgb: Long,
    val glassBorderBottomArgb: Long,
    val glassSheenTopArgb: Long,
)

object KybercallThemePalette {

    fun hsvToArgb(hueDegrees: Float, saturation: Float, value: Float, alpha: Float = 1f): Long {
        val h = ((hueDegrees % 360f) + 360f) % 360f
        val s = saturation.coerceIn(0f, 1f)
        val v = value.coerceIn(0f, 1f)
        val c = v * s
        val x = c * (1f - abs(((h / 60f) % 2f) - 1f))
        val m = v - c
        val (rf, gf, bf) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        val a = (alpha.coerceIn(0f, 1f) * 255f).roundToInt().toLong() and 0xFFL
        val r = ((rf + m) * 255f).roundToInt().coerceIn(0, 255).toLong() and 0xFFL
        val g = ((gf + m) * 255f).roundToInt().coerceIn(0, 255).toLong() and 0xFFL
        val b = ((bf + m) * 255f).roundToInt().coerceIn(0, 255).toLong() and 0xFFL
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    fun withAlpha(argb: Long, alpha: Float): Long {
        val a = (alpha.coerceIn(0f, 1f) * 255f).roundToInt().toLong() and 0xFFL
        return (a shl 24) or (argb and 0x00FFFFFFL)
    }

    fun blend(baseArgb: Long, tintArgb: Long, ratio: Float): Long {
        val t = ratio.coerceIn(0f, 1f)
        val inv = 1f - t
        val a1 = ((baseArgb ushr 24) and 0xFFL).toFloat()
        val r1 = ((baseArgb ushr 16) and 0xFFL).toFloat()
        val g1 = ((baseArgb ushr 8) and 0xFFL).toFloat()
        val b1 = (baseArgb and 0xFFL).toFloat()
        val a2 = ((tintArgb ushr 24) and 0xFFL).toFloat()
        val r2 = ((tintArgb ushr 16) and 0xFFL).toFloat()
        val g2 = ((tintArgb ushr 8) and 0xFFL).toFloat()
        val b2 = (tintArgb and 0xFFL).toFloat()
        val a = (a1 * inv + a2 * t).roundToInt().coerceIn(0, 255).toLong()
        val r = (r1 * inv + r2 * t).roundToInt().coerceIn(0, 255).toLong()
        val g = (g1 * inv + g2 * t).roundToInt().coerceIn(0, 255).toLong()
        val b = (b1 * inv + b2 * t).roundToInt().coerceIn(0, 255).toLong()
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    fun relativeLuminance(argb: Long): Float {
        val r = ((argb ushr 16) and 0xFFL).toFloat() / 255f
        val g = ((argb ushr 8) and 0xFFL).toFloat() / 255f
        val b = (argb and 0xFFL).toFloat() / 255f
        return 0.2126f * r + 0.7152f * g + 0.0722f * b
    }

    fun resolve(rawConfig: KybercallThemeConfig): ResolvedThemeTokens {
        val cfg = rawConfig.clamped()
        val isLight = cfg.surfaceMode == SurfaceMode.LIGHT
        val isPitchBlackOled = cfg.isPitchBlackOled

        val (rawPrimary, rawSecondary) = if (cfg.accentPreset == AccentPreset.CUSTOM) {
            val p = hsvToArgb(cfg.customHueDegrees, if (isLight) 0.76f else 0.72f, if (isLight) 0.72f else 0.94f)
            val s = hsvToArgb(cfg.customHueDegrees + 42f, if (isLight) 0.68f else 0.66f, if (isLight) 0.70f else 0.92f)
            p to s
        } else if (isLight && cfg.accentPreset == AccentPreset.MONOCHROME) {
            0xFF334155L to 0xFF475569L
        } else if (isLight) {
            // Deepen bright neon accents slightly on light surfaces for crisp readability
            blend(cfg.accentPreset.primaryArgb, 0xFF0A141EL, 0.24f) to
                blend(cfg.accentPreset.secondaryArgb, 0xFF0A141EL, 0.22f)
        } else {
            cfg.accentPreset.primaryArgb to cfg.accentPreset.secondaryArgb
        }

        val onPrimary = if (relativeLuminance(rawPrimary) > 0.52f) 0xFF081016L else 0xFFFFFFFFL
        val onSecondary = if (relativeLuminance(rawSecondary) > 0.52f) 0xFF081016L else 0xFFFFFFFFL

        val background = when (cfg.surfaceMode) {
            SurfaceMode.DARK -> 0xFF090E14L
            SurfaceMode.OLED -> 0xFF000000L
            SurfaceMode.LIGHT -> 0xFFF1F5F9L
        }
        val onBackground = when {
            isLight -> 0xFF0F172AL
            isPitchBlackOled -> 0xFFF2F5F8L
            else -> 0xFFEDF3F8L
        }
        val surface = when {
            isPitchBlackOled -> 0xFF000000L
            cfg.surfaceMode == SurfaceMode.DARK -> 0xFF121A23L
            cfg.surfaceMode == SurfaceMode.OLED -> 0xFF0B0F14L
            else -> 0xFFFFFFFFL
        }
        val surfaceVariant = when {
            isPitchBlackOled -> 0xFF0A0D12L
            cfg.surfaceMode == SurfaceMode.DARK -> 0xFF1B2634L
            cfg.surfaceMode == SurfaceMode.OLED -> 0xFF141B24L
            else -> 0xFFE2E8F0L
        }
        val onSurfaceVariant = when {
            isLight -> 0xFF475569L
            isPitchBlackOled -> 0xFFA2AEBBL
            else -> 0xFF9FB0C2L
        }
        val outline = when {
            isLight -> 0xFFCBD5E1L
            isPitchBlackOled -> 0xFF485362L
            else -> 0xFF2D3E4EL
        }

        val primaryContainer = when {
            isLight -> blend(0xFFFFFFFFL, rawPrimary, 0.18f)
            isPitchBlackOled -> blend(0xFF000000L, rawPrimary, 0.16f)
            else -> blend(background, rawPrimary, 0.24f)
        }
        val onPrimaryContainer = if (isLight) {
            blend(rawPrimary, 0xFF000000L, 0.35f)
        } else {
            rawPrimary
        }
        val secondaryContainer = when {
            isLight -> blend(0xFFFFFFFFL, rawSecondary, 0.18f)
            isPitchBlackOled -> blend(0xFF000000L, rawSecondary, 0.16f)
            else -> blend(background, rawSecondary, 0.24f)
        }
        val onSecondaryContainer = if (isLight) {
            blend(rawSecondary, 0xFF000000L, 0.32f)
        } else {
            rawSecondary
        }

        // Liquid-Glass translucency & specular rim highlights (overridden to pure #000000 interiors
        // with crisp gray/accent hairline outlines when OLED Pitch-Black Energy Saver is active)
        val fillAlpha = cfg.glassOpacity
        val glassFill = when {
            isPitchBlackOled -> 0xFF000000L
            isLight -> withAlpha(0xFFFFFFFFL, (fillAlpha + 0.24f).coerceIn(0.32f, 0.88f))
            else -> withAlpha(blend(surface, rawPrimary, 0.06f), fillAlpha)
        }
        val glassElevated = when {
            isPitchBlackOled -> 0xFF000000L
            isLight -> withAlpha(0xFFFFFFFFL, (fillAlpha + 0.34f).coerceIn(0.45f, 0.94f))
            else -> withAlpha(blend(surfaceVariant, rawPrimary, 0.08f), (fillAlpha + 0.16f).coerceIn(0.28f, 0.92f))
        }
        val glassBorderTop = when {
            isPitchBlackOled -> 0xFF5A6778L
            isLight -> withAlpha(0xFFFFFFFFL, 0.85f)
            else -> withAlpha(0xFFFFFFFFL, 0.28f)
        }
        val glassBorderBottom = when {
            isPitchBlackOled -> blend(0xFF394350L, rawPrimary, 0.26f)
            isLight -> withAlpha(rawPrimary, 0.22f)
            else -> withAlpha(rawPrimary, 0.20f)
        }
        val glassSheenTop = when {
            isPitchBlackOled -> 0x00000000L
            isLight -> withAlpha(0xFFFFFFFFL, 0.42f)
            else -> withAlpha(0xFFFFFFFFL, 0.11f)
        }

        return ResolvedThemeTokens(
            isLight = isLight,
            isPitchBlackOled = isPitchBlackOled,
            primaryArgb = rawPrimary,
            onPrimaryArgb = onPrimary,
            primaryContainerArgb = primaryContainer,
            onPrimaryContainerArgb = onPrimaryContainer,
            secondaryArgb = rawSecondary,
            onSecondaryArgb = onSecondary,
            secondaryContainerArgb = secondaryContainer,
            onSecondaryContainerArgb = onSecondaryContainer,
            backgroundArgb = background,
            onBackgroundArgb = onBackground,
            surfaceArgb = surface,
            onSurfaceArgb = onBackground,
            surfaceVariantArgb = surfaceVariant,
            onSurfaceVariantArgb = onSurfaceVariant,
            outlineArgb = outline,
            glassFillArgb = glassFill,
            glassElevatedFillArgb = glassElevated,
            glassBorderTopArgb = glassBorderTop,
            glassBorderBottomArgb = glassBorderBottom,
            glassSheenTopArgb = glassSheenTop,
        )
    }
}

class KybercallThemeStore(private val appContext: Context) {

    companion object {
        private const val PREFS = "kybercall_theme_prefs"
        private const val KEY_SURFACE_MODE = "surface_mode"
        private const val KEY_OLED_PITCH_BLACK = "oled_pitch_black"
        private const val KEY_ACCENT_PRESET = "accent_preset"
        private const val KEY_CUSTOM_HUE = "custom_hue"
        private const val KEY_GLASS_ENABLED = "glass_enabled"
        private const val KEY_GLASS_OPACITY = "glass_opacity"
        private const val KEY_BACKDROP_PRESET = "backdrop_preset"
        private const val KEY_WALLPAPER_PATH = "wallpaper_path"
        private const val KEY_WALLPAPER_BLUR = "wallpaper_blur_dp"
        private const val KEY_WALLPAPER_DIM = "wallpaper_dim_alpha"
        private const val MAX_WALLPAPER_EDGE = 1600
    }

    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val _config = MutableStateFlow(loadConfig())
    val config: StateFlow<KybercallThemeConfig> = _config.asStateFlow()

    private val _wallpaperVersion = MutableStateFlow(0L)
    val wallpaperVersion: StateFlow<Long> = _wallpaperVersion.asStateFlow()

    fun update(transform: (KybercallThemeConfig) -> KybercallThemeConfig) {
        val next = transform(_config.value).clamped()
        _config.value = next
        persist(next)
    }

    fun resetDefaults() {
        val existingPath = _config.value.customWallpaperPath
        if (!existingPath.isNullOrBlank()) {
            runCatching { File(existingPath).delete() }
        }
        val def = KybercallThemeConfig()
        _config.value = def
        persist(def)
        _wallpaperVersion.value = _wallpaperVersion.value + 1L
    }

    /**
     * Copies and downscales a user-chosen gallery image into app-private storage so the
     * wallpaper persists cleanly across app restarts without temporary URI permission expiry.
     */
    fun saveCustomWallpaper(uri: Uri): Result<String> = runCatching {
        val resolver = appContext.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        } ?: error("Unable to open selected image")

        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            error("Selected file is not a valid image")
        }

        val maxDim = max(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (maxDim / sample > MAX_WALLPAPER_EDGE) {
            sample *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = resolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        } ?: error("Failed to decode selected image")

        val finalBitmap = scaleBitmapIfNeeded(decoded, MAX_WALLPAPER_EDGE)
        val themeDir = File(appContext.filesDir, "theme").apply { mkdirs() }
        val outFile = File(themeDir, "custom_wallpaper.jpg")
        FileOutputStream(outFile).use { fos ->
            finalBitmap.compress(Bitmap.CompressFormat.JPEG, 88, fos)
        }
        if (finalBitmap !== decoded) {
            finalBitmap.recycle()
        }
        decoded.recycle()

        update {
            it.copy(
                customWallpaperPath = outFile.absolutePath,
                backdropPreset = BackdropPreset.CUSTOM_IMAGE,
            )
        }
        _wallpaperVersion.value = _wallpaperVersion.value + 1L
        outFile.absolutePath
    }

    fun clearCustomWallpaper() {
        val path = _config.value.customWallpaperPath
        if (!path.isNullOrBlank()) {
            runCatching { File(path).delete() }
        }
        update {
            it.copy(
                customWallpaperPath = null,
                backdropPreset = if (it.backdropPreset == BackdropPreset.CUSTOM_IMAGE) {
                    BackdropPreset.AURORA_EMERALD
                } else {
                    it.backdropPreset
                },
            )
        }
        _wallpaperVersion.value = _wallpaperVersion.value + 1L
    }

    fun loadWallpaperBitmap(path: String?): Bitmap? {
        if (path.isNullOrBlank()) return null
        val file = File(path)
        if (!file.exists()) return null
        return runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
    }

    private fun scaleBitmapIfNeeded(src: Bitmap, maxEdge: Int): Bitmap {
        val longest = max(src.width, src.height)
        if (longest <= maxEdge) return src
        val scale = maxEdge.toFloat() / longest.toFloat()
        val matrix = Matrix().apply { postScale(scale, scale) }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
    }

    private fun loadConfig(): KybercallThemeConfig {
        val surface = prefs.getString(KEY_SURFACE_MODE, null)
            ?.let { runCatching { SurfaceMode.valueOf(it) }.getOrNull() }
            ?: SurfaceMode.DARK
        val accent = prefs.getString(KEY_ACCENT_PRESET, null)
            ?.let { runCatching { AccentPreset.valueOf(it) }.getOrNull() }
            ?: AccentPreset.EMERALD
        val backdrop = prefs.getString(KEY_BACKDROP_PRESET, null)
            ?.let { runCatching { BackdropPreset.valueOf(it) }.getOrNull() }
            ?: BackdropPreset.AURORA_EMERALD
        val path = prefs.getString(KEY_WALLPAPER_PATH, null)?.takeIf { File(it).exists() }
        val resolvedBackdrop = if (backdrop == BackdropPreset.CUSTOM_IMAGE && path == null) {
            BackdropPreset.AURORA_EMERALD
        } else {
            backdrop
        }
        return KybercallThemeConfig(
            surfaceMode = surface,
            oledPitchBlack = prefs.getBoolean(KEY_OLED_PITCH_BLACK, true),
            accentPreset = accent,
            customHueDegrees = prefs.getFloat(KEY_CUSTOM_HUE, 160f),
            glassEnabled = prefs.getBoolean(KEY_GLASS_ENABLED, true),
            glassOpacity = prefs.getFloat(KEY_GLASS_OPACITY, 0.42f),
            backdropPreset = resolvedBackdrop,
            customWallpaperPath = path,
            wallpaperBlurDp = prefs.getFloat(KEY_WALLPAPER_BLUR, 14f),
            wallpaperDimAlpha = prefs.getFloat(KEY_WALLPAPER_DIM, 0.34f),
        ).clamped()
    }

    private fun persist(cfg: KybercallThemeConfig) {
        prefs.edit()
            .putString(KEY_SURFACE_MODE, cfg.surfaceMode.name)
            .putBoolean(KEY_OLED_PITCH_BLACK, cfg.oledPitchBlack)
            .putString(KEY_ACCENT_PRESET, cfg.accentPreset.name)
            .putFloat(KEY_CUSTOM_HUE, cfg.customHueDegrees)
            .putBoolean(KEY_GLASS_ENABLED, cfg.glassEnabled)
            .putFloat(KEY_GLASS_OPACITY, cfg.glassOpacity)
            .putString(KEY_BACKDROP_PRESET, cfg.backdropPreset.name)
            .putString(KEY_WALLPAPER_PATH, cfg.customWallpaperPath)
            .putFloat(KEY_WALLPAPER_BLUR, cfg.wallpaperBlurDp)
            .putFloat(KEY_WALLPAPER_DIM, cfg.wallpaperDimAlpha)
            .apply()
    }
}
