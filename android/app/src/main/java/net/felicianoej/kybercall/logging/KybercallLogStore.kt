package net.felicianoej.kybercall.logging

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

enum class KybercallLogLevel(val priority: Int, val shortLabel: String) {
    OFF(0, "OFF"),
    ERROR(1, "ERR"),
    WARN(2, "WRN"),
    INFO(3, "INF"),
    DEBUG(4, "DBG"),
    TRACE(5, "TRC");

    companion object {
        fun fromNameOrDefault(name: String?, fallback: KybercallLogLevel = INFO): KybercallLogLevel =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: fallback
    }
}

enum class LogSource(val label: String) {
    ALL("All"),
    RUST("Rust"),
    ANDROID("Android");

    companion object {
        fun fromName(name: String?): LogSource =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: ANDROID
    }
}

data class KybercallLogConfig(
    val enabled: Boolean = true,
    val minLevel: KybercallLogLevel = KybercallLogLevel.INFO,
    val maxSizeBytes: Long = 5L * 1024L * 1024L,
) {
    companion object {
        val SIZE_PRESETS_MB: List<Int> = listOf(1, 5, 10, 25)
    }
}

data class KybercallLogEntry(
    val id: Long,
    val timestampMs: Long,
    val level: KybercallLogLevel,
    val source: LogSource,
    val tag: String,
    val message: String,
)

/**
 * Pure-Kotlin filtering, serialization, and size-capped log rotation utilities (JVM unit-tested).
 */
object KybercallLogCodec {
    fun encodeLine(entry: KybercallLogEntry): String {
        val cleanTag = entry.tag.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')
        val cleanMsg = entry.message.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')
        return "${entry.timestampMs}\t${entry.level.name}\t${entry.source.name}\t$cleanTag\t$cleanMsg"
    }

    fun decodeLine(line: String, id: Long): KybercallLogEntry? {
        if (line.isBlank()) return null
        val parts = line.split('\t', limit = 5)
        if (parts.size < 5) return null
        val ts = parts[0].toLongOrNull() ?: return null
        val lvl = KybercallLogLevel.fromNameOrDefault(parts[1], KybercallLogLevel.INFO)
        val src = LogSource.fromName(parts[2])
        return KybercallLogEntry(
            id = id,
            timestampMs = ts,
            level = lvl,
            source = src,
            tag = parts[3],
            message = parts[4],
        )
    }

    fun filterEntries(
        entries: List<KybercallLogEntry>,
        query: String,
        levelFilter: KybercallLogLevel?,
        sourceFilter: LogSource,
    ): List<KybercallLogEntry> {
        val q = query.trim()
        return entries.filter { e ->
            val levelOk = levelFilter == null || e.level.priority <= levelFilter.priority
            val sourceOk = sourceFilter == LogSource.ALL || e.source == sourceFilter
            val queryOk = q.isEmpty() ||
                e.message.contains(q, ignoreCase = true) ||
                e.tag.contains(q, ignoreCase = true) ||
                e.level.shortLabel.contains(q, ignoreCase = true)
            levelOk && sourceOk && queryOk
        }
    }

    /**
     * Trims [file] on a clean UTF-8 newline boundary whenever its size exceeds [maxBytes],
     * retaining the newest ~80% of log bytes so storage stays strictly bounded.
     */
    fun trimFileToMaxBytes(file: File, maxBytes: Long): Long {
        if (!file.exists()) return 0L
        val cap = maxBytes.coerceAtLeast(32L * 1024L)
        val len = file.length()
        if (len <= cap) return len

        val bytes = file.readBytes()
        val keepBytes = ((cap * 4L) / 5L).toInt().coerceIn(4096, bytes.size)
        var start = (bytes.size - keepBytes).coerceAtLeast(0)
        // Advance to next newline so we never leave a half-truncated first record.
        while (start < bytes.size && bytes[start] != '\n'.code.toByte()) {
            start++
        }
        if (start < bytes.size && bytes[start] == '\n'.code.toByte()) {
            start++
        }
        val trimmed = if (start < bytes.size) bytes.copyOfRange(start, bytes.size) else ByteArray(0)
        file.writeBytes(trimmed)
        return trimmed.size.toLong()
    }
}

/**
 * Lightweight static hook allowing Android pipelines and UI screens to emit directly into the
 * active [KybercallLogStore] while mirroring to Android's system `Log`.
 */
object KybercallLog {
    @Volatile
    private var activeStore: KybercallLogStore? = null

    fun attach(store: KybercallLogStore) {
        activeStore = store
    }

    fun e(tag: String, message: String, throwable: Throwable? = null) {
        val full = if (throwable != null) "$message: ${throwable.message}" else message
        Log.e(tag, full, throwable)
        activeStore?.record(KybercallLogLevel.ERROR, LogSource.ANDROID, tag, full)
    }

    fun w(tag: String, message: String) {
        Log.w(tag, message)
        activeStore?.record(KybercallLogLevel.WARN, LogSource.ANDROID, tag, message)
    }

    fun i(tag: String, message: String) {
        Log.i(tag, message)
        activeStore?.record(KybercallLogLevel.INFO, LogSource.ANDROID, tag, message)
    }

    fun d(tag: String, message: String) {
        Log.d(tag, message)
        activeStore?.record(KybercallLogLevel.DEBUG, LogSource.ANDROID, tag, message)
    }
}

/**
 * Persistent size-capped rolling log store unifying Rust (`kybercall_*`, `iroh`, `moq_net`) and
 * Android (`VideoCallPipeline`, `AudioCallPipeline`, `CameraX`, `Telecom`) diagnostic events.
 */
class KybercallLogStore(appContext: Context) {

    companion object {
        private const val PREFS = "kybercall_dev_logs"
        private const val KEY_ENABLED = "log_enabled"
        private const val KEY_LEVEL = "log_level"
        private const val KEY_MAX_BYTES = "log_max_bytes"
        private const val MAX_MEMORY_ENTRIES = 2_000
    }

    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val logDir = File(appContext.filesDir, "logs").apply { mkdirs() }
    private val logFile = File(logDir, "kybercall.log")
    private val ioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "kybercall-log-io").apply { isDaemon = true }
    }
    private val fileLock = Any()
    private val nextId = AtomicLong(1L)

    private val _config = MutableStateFlow(loadConfig())
    val config: StateFlow<KybercallLogConfig> = _config.asStateFlow()

    private val _entries = MutableStateFlow<List<KybercallLogEntry>>(emptyList())
    val entries: StateFlow<List<KybercallLogEntry>> = _entries.asStateFlow()

    private val _diskSizeBytes = MutableStateFlow(if (logFile.exists()) logFile.length() else 0L)
    val diskSizeBytes: StateFlow<Long> = _diskSizeBytes.asStateFlow()

    private val ringBuffer = ArrayDeque<KybercallLogEntry>(MAX_MEMORY_ENTRIES)

    init {
        KybercallLog.attach(this)
        ioExecutor.execute { loadTailFromDisk() }
    }

    private fun loadConfig(): KybercallLogConfig {
        val enabled = prefs.getBoolean(KEY_ENABLED, true)
        val level = KybercallLogLevel.fromNameOrDefault(prefs.getString(KEY_LEVEL, KybercallLogLevel.INFO.name))
        val maxBytes = prefs.getLong(KEY_MAX_BYTES, 5L * 1024L * 1024L)
        return KybercallLogConfig(enabled = enabled, minLevel = level, maxSizeBytes = maxBytes)
    }

    fun updateConfig(
        enabled: Boolean = _config.value.enabled,
        minLevel: KybercallLogLevel = _config.value.minLevel,
        maxSizeBytes: Long = _config.value.maxSizeBytes,
    ): KybercallLogConfig {
        val updated = KybercallLogConfig(
            enabled = enabled,
            minLevel = minLevel,
            maxSizeBytes = maxSizeBytes.coerceIn(256L * 1024L, 50L * 1024L * 1024L),
        )
        prefs.edit()
            .putBoolean(KEY_ENABLED, updated.enabled)
            .putString(KEY_LEVEL, updated.minLevel.name)
            .putLong(KEY_MAX_BYTES, updated.maxSizeBytes)
            .apply()
        _config.value = updated
        ioExecutor.execute {
            synchronized(fileLock) {
                _diskSizeBytes.value = runCatching {
                    KybercallLogCodec.trimFileToMaxBytes(logFile, updated.maxSizeBytes)
                }.getOrDefault(0L)
            }
        }
        return updated
    }

    fun record(
        level: KybercallLogLevel,
        source: LogSource,
        tag: String,
        message: String,
        timestampMs: Long = System.currentTimeMillis(),
    ) {
        val cfg = _config.value
        if (!cfg.enabled || cfg.minLevel == KybercallLogLevel.OFF) return
        if (level.priority > cfg.minLevel.priority) return

        val entry = KybercallLogEntry(
            id = nextId.getAndIncrement(),
            timestampMs = timestampMs,
            level = level,
            source = source,
            tag = tag,
            message = message,
        )

        synchronized(ringBuffer) {
            if (ringBuffer.size >= MAX_MEMORY_ENTRIES) {
                ringBuffer.removeFirst()
            }
            ringBuffer.addLast(entry)
            _entries.value = ringBuffer.toList()
        }

        ioExecutor.execute {
            synchronized(fileLock) {
                runCatching {
                    logDir.mkdirs()
                    logFile.appendText(KybercallLogCodec.encodeLine(entry) + "\n")
                    val len = logFile.length()
                    _diskSizeBytes.value = if (len > cfg.maxSizeBytes) {
                        KybercallLogCodec.trimFileToMaxBytes(logFile, cfg.maxSizeBytes)
                    } else {
                        len
                    }
                }
            }
        }
    }

    /** Queries the full persisted log file (including entries older than the live ring buffer). */
    fun queryAllPersisted(
        query: String,
        levelFilter: KybercallLogLevel?,
        sourceFilter: LogSource,
        maxResults: Int = 2_000,
    ): List<KybercallLogEntry> {
        val all = synchronized(fileLock) {
            if (!logFile.exists()) {
                synchronized(ringBuffer) { ringBuffer.toList() }
            } else {
                var id = 1L
                runCatching {
                    logFile.readLines().mapNotNull { line ->
                        KybercallLogCodec.decodeLine(line, id++)
                    }
                }.getOrDefault(emptyList())
            }
        }
        val filtered = KybercallLogCodec.filterEntries(all, query, levelFilter, sourceFilter)
        return if (filtered.size > maxResults) filtered.takeLast(maxResults) else filtered
    }

    fun formatEntriesAsText(entries: List<KybercallLogEntry>): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        return buildString {
            entries.forEach { e ->
                append(fmt.format(Date(e.timestampMs)))
                append(" [").append(e.level.shortLabel).append("] ")
                append("[").append(e.source.label).append("] ")
                append(e.tag).append(": ").append(e.message).append('\n')
            }
        }
    }

    fun clearLogs() {
        synchronized(ringBuffer) {
            ringBuffer.clear()
            _entries.value = emptyList()
        }
        ioExecutor.execute {
            synchronized(fileLock) {
                runCatching {
                    if (logFile.exists()) logFile.writeText("")
                }
                _diskSizeBytes.value = 0L
            }
        }
    }

    private fun loadTailFromDisk() {
        synchronized(fileLock) {
            if (!logFile.exists()) return
            _diskSizeBytes.value = logFile.length()
            val lines = runCatching { logFile.readLines() }.getOrDefault(emptyList())
            val tail = if (lines.size > MAX_MEMORY_ENTRIES) lines.takeLast(MAX_MEMORY_ENTRIES) else lines
            val parsed = tail.mapNotNull { KybercallLogCodec.decodeLine(it, nextId.getAndIncrement()) }
            synchronized(ringBuffer) {
                ringBuffer.clear()
                ringBuffer.addAll(parsed)
                _entries.value = ringBuffer.toList()
            }
        }
    }
}
