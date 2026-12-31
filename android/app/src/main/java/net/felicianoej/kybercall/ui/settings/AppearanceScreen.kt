package net.felicianoej.kybercall.ui.settings

import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import net.felicianoej.kybercall.ui.theme.AccentPreset
import net.felicianoej.kybercall.ui.theme.BackdropPreset
import net.felicianoej.kybercall.ui.theme.KybercallGlassCard
import net.felicianoej.kybercall.ui.theme.KybercallThemeConfig
import net.felicianoej.kybercall.ui.theme.KybercallThemePalette
import net.felicianoej.kybercall.ui.theme.SurfaceMode
import net.felicianoej.kybercall.ui.theme.kybercallGlass
import net.felicianoej.kybercall.ui.theme.kybercallGlassTopBarColors
import kotlin.math.roundToInt

/**
 * Whole-app Appearance, Modern Glass UI, Color & Custom Wallpaper Studio.
 * Changes apply immediately across all screens with live visual feedback right behind this screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppearanceScreen(
    config: KybercallThemeConfig,
    onUpdateConfig: ((KybercallThemeConfig) -> KybercallThemeConfig) -> Unit,
    onPickCustomWallpaper: (Uri) -> Unit,
    onClearCustomWallpaper: () -> Unit,
    onResetDefaults: () -> Unit,
    onBack: () -> Unit,
) {
    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            onPickCustomWallpaper(uri)
        }
    }

    Scaffold(
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                colors = kybercallGlassTopBarColors(),
                title = {
                    Column {
                        Text("Appearance & Glass UI")
                        Text(
                            text = if (config.isPitchBlackOled) {
                                "OLED Pitch-Black Energy Saver · Pure #000000"
                            } else {
                                "Colors · Translucent Glass · Custom Wallpapers"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = onResetDefaults) {
                        Icon(Icons.Default.Refresh, contentDescription = "Reset Theme Defaults")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // 1. Live Interactive Preview Card
            ThemeLivePreviewCard(config = config)

            // 2. Surface Mode (Dark / OLED / Light) + OLED Pitch-Black Energy Saver
            KybercallGlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Surface Mode",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SurfaceMode.entries.forEach { mode ->
                            FilterChip(
                                selected = config.surfaceMode == mode,
                                onClick = { onUpdateConfig { it.copy(surfaceMode = mode) } },
                                label = { Text(mode.label) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    if (config.surfaceMode == SurfaceMode.OLED) {
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 10.dp)
                            ) {
                                Icon(
                                    Icons.Default.BatterySaver,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Column {
                                    Text(
                                        text = "Pitch-Black Energy Saver",
                                        style = MaterialTheme.typography.titleSmall
                                    )
                                    Text(
                                        text = "Keeps background, cards & chat bubbles pure #000000 (pixels off) with crisp gray, white & accent outlines.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Switch(
                                checked = config.oledPitchBlack,
                                onCheckedChange = { enabled ->
                                    onUpdateConfig { it.copy(oledPitchBlack = enabled) }
                                }
                            )
                        }
                    }
                }
            }

            // 3. Accent Colors + Custom Hue Wheel Slider
            KybercallGlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Default.Palette,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "Accent Color",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        AccentPreset.entries.forEach { preset ->
                            val selected = config.accentPreset == preset
                            val swatchColor = if (preset == AccentPreset.CUSTOM) {
                                Color(KybercallThemePalette.hsvToArgb(config.customHueDegrees, 0.78f, 0.92f))
                            } else {
                                Color(preset.primaryArgb)
                            }
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        onUpdateConfig { it.copy(accentPreset = preset) }
                                    }
                                    .padding(4.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (preset == AccentPreset.CUSTOM) {
                                                Brush.sweepGradient(
                                                    listOf(
                                                        Color(0xFFFF5A67),
                                                        Color(0xFFF5B74C),
                                                        Color(0xFF2CE5A7),
                                                        Color(0xFF38BDF8),
                                                        Color(0xFFC084FC),
                                                        Color(0xFFFF5A67),
                                                    )
                                                )
                                            } else {
                                                Brush.linearGradient(listOf(swatchColor, Color(preset.secondaryArgb)))
                                            }
                                        )
                                        .border(
                                            width = if (selected) 2.5.dp else 1.dp,
                                            color = if (selected) MaterialTheme.colorScheme.onSurface else Color.White.copy(alpha = 0.25f),
                                            shape = CircleShape
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (selected) {
                                        Icon(
                                            Icons.Default.Check,
                                            contentDescription = "Selected",
                                            tint = Color.Black,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                                Text(
                                    text = preset.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    if (config.accentPreset == AccentPreset.CUSTOM) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("Custom Hue", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "${config.customHueDegrees.roundToInt()}°",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(8.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(
                                        Brush.horizontalGradient(
                                            listOf(
                                                Color(0xFFFF3B30),
                                                Color(0xFFFFCC00),
                                                Color(0xFF34C759),
                                                Color(0xFF00C7BE),
                                                Color(0xFF007AFF),
                                                Color(0xFFAF52DE),
                                                Color(0xFFFF2D55),
                                                Color(0xFFFF3B30),
                                            )
                                        )
                                    )
                            )
                            Slider(
                                value = config.customHueDegrees,
                                onValueChange = { hue ->
                                    onUpdateConfig { it.copy(customHueDegrees = hue) }
                                },
                                valueRange = 0f..359f
                            )
                        }
                    }
                }
            }

            // 4. Modern Glass UI Controls
            KybercallGlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                Icons.Default.AutoAwesome,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Column {
                                Text(
                                    text = "Modern Glass UI",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    text = if (config.isPitchBlackOled) {
                                        "Paused by OLED Pitch-Black Energy Saver (outline-only #000000 cards)"
                                    } else {
                                        "Translucent frosted surfaces with specular glass rims"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Switch(
                            checked = config.glassEnabled && !config.isPitchBlackOled,
                            enabled = !config.isPitchBlackOled,
                            onCheckedChange = { enabled ->
                                onUpdateConfig { it.copy(glassEnabled = enabled) }
                            }
                        )
                    }

                    if (config.isPitchBlackOled) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(
                                onClick = { onUpdateConfig { it.copy(oledPitchBlack = false) } }
                            ) {
                                Text("Disable Pitch-Black to Customize Glass")
                            }
                        }
                    } else if (config.glassEnabled) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Glass Opacity", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "${(config.glassOpacity * 100f).roundToInt()}%",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Slider(
                            value = config.glassOpacity,
                            onValueChange = { alpha ->
                                onUpdateConfig { it.copy(glassOpacity = alpha) }
                            },
                            valueRange = 0.15f..0.85f
                        )
                    }
                }
            }

            // 5. Swappable Background & Custom Gallery Wallpaper
            KybercallGlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Default.Image,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary
                        )
                        Text(
                            text = "App Background & Wallpaper",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }

                    if (config.isPitchBlackOled) {
                        Text(
                            text = "Wallpapers and Aurora glows are turned off (#000000) while OLED Pitch-Black Energy Saver is enabled to save battery.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(
                                onClick = { onUpdateConfig { it.copy(oledPitchBlack = false) } }
                            ) {
                                Text("Disable Pitch-Black for Backdrops")
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        BackdropPreset.entries
                            .filter { it != BackdropPreset.CUSTOM_IMAGE || !config.customWallpaperPath.isNullOrBlank() }
                            .forEach { preset ->
                                FilterChip(
                                    selected = !config.isPitchBlackOled && config.backdropPreset == preset,
                                    enabled = !config.isPitchBlackOled,
                                    onClick = { onUpdateConfig { it.copy(backdropPreset = preset) } },
                                    label = { Text(preset.label) }
                                )
                            }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = { imagePicker.launch("image/*") },
                            enabled = !config.isPitchBlackOled,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                if (config.customWallpaperPath != null) "Swap Gallery Photo" else "Choose Gallery Photo"
                            )
                        }
                        if (config.customWallpaperPath != null) {
                            OutlinedButton(
                                onClick = onClearCustomWallpaper,
                                enabled = !config.isPitchBlackOled
                            ) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = "Clear Photo", modifier = Modifier.size(18.dp))
                            }
                        }
                    }

                    if (!config.isPitchBlackOled && config.backdropPreset == BackdropPreset.CUSTOM_IMAGE && config.customWallpaperPath != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Wallpaper Frosted Blur", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                    "${config.wallpaperBlurDp.roundToInt()} dp"
                                } else {
                                    "Android 12+"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Slider(
                            value = config.wallpaperBlurDp,
                            enabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
                            onValueChange = { blur ->
                                onUpdateConfig { it.copy(wallpaperBlurDp = blur) }
                            },
                            valueRange = 0f..32f
                        )
                    }

                    if (!config.isPitchBlackOled && config.backdropPreset != BackdropPreset.SOLID) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Background Dimming", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "${(config.wallpaperDimAlpha * 100f).roundToInt()}%",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Slider(
                            value = config.wallpaperDimAlpha,
                            onValueChange = { dim ->
                                onUpdateConfig { it.copy(wallpaperDimAlpha = dim) }
                            },
                            valueRange = 0f..0.75f
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ThemeLivePreviewCard(config: KybercallThemeConfig) {
    val modeBadge = when {
        config.isPitchBlackOled -> "OLED Pitch-Black · Energy Saver"
        config.glassEnabled -> "${config.surfaceMode.label} · Glass"
        else -> "${config.surfaceMode.label} · Solid"
    }
    KybercallGlassCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    if (config.isPitchBlackOled) Icons.Default.BatterySaver else Icons.Default.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "Live Preview · $modeBadge",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            // Incoming bubble preview
            Box(
                modifier = Modifier
                    .kybercallGlass(
                        shape = RoundedCornerShape(16.dp, 16.dp, 16.dp, 4.dp),
                        elevated = true
                    )
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Text(
                    text = if (config.isPitchBlackOled) {
                        "Pitch-black #000000 OLED canvas with crisp gray borders ✨"
                    } else {
                        "Hey! This translucent glass UI looks super crisp ✨"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            // Outgoing accent bubble preview
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                Box(
                    modifier = Modifier
                        .kybercallGlass(
                            shape = RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp),
                            accentTint = MaterialTheme.colorScheme.primary
                        )
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = if (config.isPitchBlackOled) {
                            "Pure black interior + colored accent outline 🔒"
                        } else {
                            "Fully E2EE over Signal PQXDH 🔒"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}
