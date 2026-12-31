package net.felicianoej.kybercall.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.VerticalAlignBottom
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.felicianoej.kybercall.logging.LogSource
import net.felicianoej.kybercall.logging.KybercallLogCodec
import net.felicianoej.kybercall.logging.KybercallLogConfig
import net.felicianoej.kybercall.logging.KybercallLogEntry
import net.felicianoej.kybercall.logging.KybercallLogLevel
import net.felicianoej.kybercall.ui.theme.KybercallAmber
import net.felicianoej.kybercall.ui.theme.KybercallCrimson
import net.felicianoej.kybercall.ui.theme.KybercallCyan
import net.felicianoej.kybercall.ui.theme.KybercallEmerald
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Developer Diagnostics & Log Viewer screen.
 *
 * Allows live configuration of logging enablement, severity level (synced dynamically to both
 * Rust `tracing` and Android), maximum rolling disk size, full-text querying, source/severity
 * filtering, auto-tailing, copying, exporting, and clearing logs.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeveloperLogsScreen(
    config: KybercallLogConfig,
    liveEntries: List<KybercallLogEntry>,
    diskSizeBytes: Long,
    onUpdateConfig: (enabled: Boolean, minLevel: KybercallLogLevel, maxSizeBytes: Long) -> Unit,
    onQueryPersisted: suspend (query: String, level: KybercallLogLevel?, source: LogSource) -> List<KybercallLogEntry>,
    onFormatExport: (List<KybercallLogEntry>) -> String,
    onClearLogs: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    var showConfigPanel by remember { mutableStateOf(true) }
    var searchQuery by remember { mutableStateOf("") }
    var levelFilter by remember { mutableStateOf<KybercallLogLevel?>(null) }
    var sourceFilter by remember { mutableStateOf(LogSource.ALL) }
    var searchDiskArchive by remember { mutableStateOf(false) }
    var archiveResults by remember { mutableStateOf<List<KybercallLogEntry>>(emptyList()) }
    var autoScroll by remember { mutableStateOf(true) }
    var expandedId by remember { mutableStateOf<Long?>(null) }

    LaunchedEffect(searchDiskArchive, searchQuery, levelFilter, sourceFilter, liveEntries.size) {
        if (searchDiskArchive) {
            archiveResults = withContext(Dispatchers.IO) {
                onQueryPersisted(searchQuery, levelFilter, sourceFilter)
            }
        }
    }

    val visibleEntries = remember(liveEntries, archiveResults, searchDiskArchive, searchQuery, levelFilter, sourceFilter) {
        if (searchDiskArchive) {
            archiveResults
        } else {
            KybercallLogCodec.filterEntries(liveEntries, searchQuery, levelFilter, sourceFilter)
        }
    }

    LaunchedEffect(visibleEntries.size, autoScroll) {
        if (autoScroll && visibleEntries.isNotEmpty()) {
            runCatching { listState.animateScrollToItem(visibleEntries.lastIndex) }
        }
    }

    Scaffold(
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground,
        topBar = {
            TopAppBar(
                colors = net.felicianoej.kybercall.ui.theme.kybercallGlassTopBarColors(),
                title = {
                    Column {
                        Text("Developer Logs")
                        Text(
                            text = "${visibleEntries.size} shown · ${formatBytes(diskSizeBytes)} / ${formatBytes(config.maxSizeBytes)}",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { autoScroll = !autoScroll }) {
                        Icon(
                            Icons.Default.VerticalAlignBottom,
                            contentDescription = "Auto-scroll to latest",
                            tint = if (autoScroll) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = {
                        val text = onFormatExport(visibleEntries)
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("Kybercall Logs", text))
                    }) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "Copy filtered logs")
                    }
                    IconButton(onClick = {
                        val text = onFormatExport(visibleEntries)
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, "Kybercall Diagnostic Logs")
                            putExtra(Intent.EXTRA_TEXT, text)
                        }
                        context.startActivity(Intent.createChooser(intent, "Export Kybercall Logs"))
                    }) {
                        Icon(Icons.Default.Share, contentDescription = "Share logs")
                    }
                    IconButton(onClick = onClearLogs) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = "Clear logs", tint = KybercallCrimson)
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Collapsible Logging Configuration Card
            net.felicianoej.kybercall.ui.theme.KybercallGlassCard(
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showConfigPanel = !showConfigPanel },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Logging Configuration (${if (config.enabled) config.minLevel.name else "OFF"})",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Icon(
                            imageVector = if (showConfigPanel) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = null
                        )
                    }

                    if (showConfigPanel) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Capture Rust + Android Logs", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    text = "Records QUIC, MoQ, Signal, codecs, and disconnects.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = config.enabled,
                                onCheckedChange = { onUpdateConfig(it, config.minLevel, config.maxSizeBytes) }
                            )
                        }

                        Text("Capture Level", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(
                                KybercallLogLevel.ERROR,
                                KybercallLogLevel.WARN,
                                KybercallLogLevel.INFO,
                                KybercallLogLevel.DEBUG,
                                KybercallLogLevel.TRACE,
                            ).forEach { lvl ->
                                FilterChip(
                                    selected = config.minLevel == lvl,
                                    onClick = { onUpdateConfig(config.enabled, lvl, config.maxSizeBytes) },
                                    label = { Text(lvl.name) }
                                )
                            }
                        }

                        Text("Max Rolling Log Size", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            KybercallLogConfig.SIZE_PRESETS_MB.forEach { mb ->
                                val bytes = mb.toLong() * 1024L * 1024L
                                FilterChip(
                                    selected = config.maxSizeBytes == bytes,
                                    onClick = { onUpdateConfig(config.enabled, config.minLevel, bytes) },
                                    label = { Text("$mb MB") }
                                )
                            }
                        }
                    }
                }
            }

            // Search / Query Box & Filter Chips
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Query logs (e.g. disconnect, iroh, codec, chat, quic)…") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = levelFilter == null,
                    onClick = { levelFilter = null },
                    label = { Text("All Levels") }
                )
                listOf(
                    KybercallLogLevel.ERROR,
                    KybercallLogLevel.WARN,
                    KybercallLogLevel.INFO,
                    KybercallLogLevel.DEBUG,
                ).forEach { lvl ->
                    FilterChip(
                        selected = levelFilter == lvl,
                        onClick = { levelFilter = if (levelFilter == lvl) null else lvl },
                        label = { Text("≤ ${lvl.shortLabel}") }
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                LogSource.entries.forEach { src ->
                    FilterChip(
                        selected = sourceFilter == src,
                        onClick = { sourceFilter = src },
                        label = { Text(src.label) }
                    )
                }
                FilterChip(
                    selected = searchDiskArchive,
                    onClick = {
                        searchDiskArchive = !searchDiskArchive
                        if (searchDiskArchive) {
                            scope.launch {
                                archiveResults = withContext(Dispatchers.IO) {
                                    onQueryPersisted(searchQuery, levelFilter, sourceFilter)
                                }
                            }
                        }
                    },
                    label = { Text("Full File") }
                )
            }

            // Scrollable Monospace Log Table
            if (visibleEntries.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (config.enabled) "No matching log entries." else "Logging is currently paused.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                val timeFmt = remember { SimpleDateFormat("HH:mm:ss.SSS", Locale.US) }
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF0A0F14)),
                    contentPadding = PaddingValues(vertical = 6.dp)
                ) {
                    items(visibleEntries, key = { it.id }) { entry ->
                        val isExpanded = expandedId == entry.id
                        LogRowItem(
                            entry = entry,
                            timeText = timeFmt.format(Date(entry.timestampMs)),
                            expanded = isExpanded,
                            onClick = { expandedId = if (isExpanded) null else entry.id }
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.28f))
                    }
                }
            }
        }
    }
}

@Composable
private fun LogRowItem(
    entry: KybercallLogEntry,
    timeText: String,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    val levelColor = when (entry.level) {
        KybercallLogLevel.ERROR -> KybercallCrimson
        KybercallLogLevel.WARN -> KybercallAmber
        KybercallLogLevel.INFO -> KybercallEmerald
        KybercallLogLevel.DEBUG -> KybercallCyan
        else -> Color(0xFF94A3B8)
    }
    val sourceColor = if (entry.source == LogSource.RUST) Color(0xFFF97316) else KybercallCyan

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = timeText,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = Color(0xFF64748B)
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(levelColor.copy(alpha = 0.18f))
                    .padding(horizontal = 5.dp, vertical = 1.dp)
            ) {
                Text(
                    text = entry.level.shortLabel,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = levelColor
                )
            }
            Text(
                text = entry.source.label.take(3).uppercase(),
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = sourceColor
            )
            Text(
                text = entry.tag,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = Color(0xFFCBD5E1),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
        Text(
            text = entry.message,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            color = Color(0xFFE2E8F0),
            maxLines = if (expanded) Int.MAX_VALUE else 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}
