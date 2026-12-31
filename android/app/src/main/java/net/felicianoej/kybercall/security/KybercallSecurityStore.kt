package net.felicianoej.kybercall.security

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.RandomAccessFile
import java.security.SecureRandom

data class KybercallSecurityConfig(
    val biometricLockEnabled: Boolean = false,
    val autoLockTimeoutSeconds: Int = 60,
    val blockScreenshots: Boolean = false,
    val maxFailedUnlocksBeforeWipe: Int = 0,
    val inactivityWipeDays: Int = 0,
    val failedUnlockCount: Int = 0,
    val lastUnlockedAtMs: Long = 0L,
    val lastBackgroundedAtMs: Long = 0L,
) {
    companion object {
        val AUTO_LOCK_PRESETS_SECONDS: List<Int> = listOf(0, 30, 60, 300, 900)
        val FAILED_WIPE_PRESETS: List<Int> = listOf(0, 5, 10, 15)
        val INACTIVITY_WIPE_PRESETS_DAYS: List<Int> = listOf(0, 7, 14, 30)
    }
}

/**
 * Pure-Kotlin security policy evaluation (JVM unit-tested without Android framework classes).
 */
object SecurityPolicyEvaluator {
    private const val MS_PER_DAY: Long = 24L * 60L * 60L * 1_000L

    fun shouldLockOnColdStart(config: KybercallSecurityConfig): Boolean = config.biometricLockEnabled

    fun shouldLockOnResume(config: KybercallSecurityConfig, nowMs: Long): Boolean {
        if (!config.biometricLockEnabled) return false
        if (config.autoLockTimeoutSeconds <= 0) return true
        val bgAt = config.lastBackgroundedAtMs
        if (bgAt <= 0L) return false
        val elapsedMs = (nowMs - bgAt).coerceAtLeast(0L)
        return elapsedMs >= config.autoLockTimeoutSeconds * 1_000L
    }

    fun shouldAutoWipeForFailedUnlocks(
        config: KybercallSecurityConfig,
        newFailedCount: Int,
    ): Boolean {
        val threshold = config.maxFailedUnlocksBeforeWipe
        return threshold > 0 && newFailedCount >= threshold
    }

    fun shouldAutoWipeForInactivity(
        config: KybercallSecurityConfig,
        nowMs: Long,
    ): Boolean {
        val days = config.inactivityWipeDays
        if (days <= 0) return false
        val lastActive = maxOf(config.lastUnlockedAtMs, config.lastBackgroundedAtMs)
        if (lastActive <= 0L) return false
        val elapsedMs = nowMs - lastActive
        return elapsedMs >= days.toLong() * MS_PER_DAY
    }

    fun formatAutoLockLabel(seconds: Int): String = when {
        seconds <= 0 -> "Immediate"
        seconds < 60 -> "${seconds}s"
        seconds % 60 == 0 -> "${seconds / 60} min"
        else -> "${seconds}s"
    }
}

/**
 * Forensic file-shredding helpers used during manual or automated self-destruct wipes.
 * Performs a cryptographically random pass followed by a zero pass and `fsync` before unlink.
 */
object KybercallSelfDestruct {
    private val rng = SecureRandom()

    fun secureOverwriteAndDelete(target: File) {
        if (!target.exists()) return
        if (target.isDirectory) {
            target.listFiles()?.forEach { child ->
                secureOverwriteAndDelete(child)
            }
            runCatching { target.delete() }
            return
        }
        runCatching {
            val len = target.length()
            if (len > 0L) {
                val buf = ByteArray(minOf(len, 64L * 1024L).toInt())
                RandomAccessFile(target, "rw").use { raf ->
                    // Pass 1: cryptographically random bytes
                    var remaining = len
                    raf.seek(0L)
                    while (remaining > 0L) {
                        val chunk = minOf(remaining, buf.size.toLong()).toInt()
                        rng.nextBytes(buf)
                        raf.write(buf, 0, chunk)
                        remaining -= chunk
                    }
                    runCatching { raf.fd.sync() }

                    // Pass 2: explicit zero overwrite
                    buf.fill(0)
                    remaining = len
                    raf.seek(0L)
                    while (remaining > 0L) {
                        val chunk = minOf(remaining, buf.size.toLong()).toInt()
                        raf.write(buf, 0, chunk)
                        remaining -= chunk
                    }
                    runCatching { raf.fd.sync() }
                }
            }
        }
        runCatching { target.delete() }
    }

    fun wipeDirectoryContents(dir: File) {
        if (!dir.exists() || !dir.isDirectory) return
        dir.listFiles()?.forEach { child ->
            secureOverwriteAndDelete(child)
        }
    }
}

/**
 * Persistent preferences store for Biometric App Lock, screenshot blocking (`FLAG_SECURE`),
 * and automated/manual Self-Destruct Wipe policies.
 */
class KybercallSecurityStore(appContext: Context) {

    companion object {
        const val PREFS_NAME = "kybercall_security_prefs"
        private const val KEY_BIOMETRIC_ENABLED = "biometric_lock_enabled"
        private const val KEY_AUTO_LOCK_SECS = "auto_lock_timeout_secs"
        private const val KEY_BLOCK_SCREENSHOTS = "block_screenshots"
        private const val KEY_MAX_FAILED_WIPE = "max_failed_unlocks_wipe"
        private const val KEY_INACTIVITY_WIPE_DAYS = "inactivity_wipe_days"
        private const val KEY_FAILED_COUNT = "failed_unlock_count"
        private const val KEY_LAST_UNLOCKED_MS = "last_unlocked_ms"
        private const val KEY_LAST_BG_MS = "last_backgrounded_ms"
    }

    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _config = MutableStateFlow(loadConfig())
    val config: StateFlow<KybercallSecurityConfig> = _config.asStateFlow()

    fun update(transform: (KybercallSecurityConfig) -> KybercallSecurityConfig) {
        val next = transform(_config.value)
        _config.value = next
        persist(next)
    }

    fun recordUnlockSuccess(nowMs: Long = System.currentTimeMillis()) {
        update {
            it.copy(
                failedUnlockCount = 0,
                lastUnlockedAtMs = nowMs,
                lastBackgroundedAtMs = 0L,
            )
        }
    }

    fun recordBackgrounded(nowMs: Long = System.currentTimeMillis()) {
        update { it.copy(lastBackgroundedAtMs = nowMs) }
    }

    /**
     * Increments the persisted failed unlock counter and returns `true` when the configured
     * failed-unlock self-destruct threshold has been reached.
     */
    fun recordUnlockFailure(): Boolean {
        val nextCount = _config.value.failedUnlockCount + 1
        val shouldWipe = SecurityPolicyEvaluator.shouldAutoWipeForFailedUnlocks(_config.value, nextCount)
        update { it.copy(failedUnlockCount = nextCount) }
        return shouldWipe
    }

    fun resetAfterWipe() {
        prefs.edit().clear().commit()
        _config.value = KybercallSecurityConfig()
    }

    private fun loadConfig(): KybercallSecurityConfig {
        return KybercallSecurityConfig(
            biometricLockEnabled = prefs.getBoolean(KEY_BIOMETRIC_ENABLED, false),
            autoLockTimeoutSeconds = prefs.getInt(KEY_AUTO_LOCK_SECS, 60),
            blockScreenshots = prefs.getBoolean(KEY_BLOCK_SCREENSHOTS, false),
            maxFailedUnlocksBeforeWipe = prefs.getInt(KEY_MAX_FAILED_WIPE, 0),
            inactivityWipeDays = prefs.getInt(KEY_INACTIVITY_WIPE_DAYS, 0),
            failedUnlockCount = prefs.getInt(KEY_FAILED_COUNT, 0),
            lastUnlockedAtMs = prefs.getLong(KEY_LAST_UNLOCKED_MS, 0L),
            lastBackgroundedAtMs = prefs.getLong(KEY_LAST_BG_MS, 0L),
        )
    }

    private fun persist(cfg: KybercallSecurityConfig) {
        prefs.edit()
            .putBoolean(KEY_BIOMETRIC_ENABLED, cfg.biometricLockEnabled)
            .putInt(KEY_AUTO_LOCK_SECS, cfg.autoLockTimeoutSeconds)
            .putBoolean(KEY_BLOCK_SCREENSHOTS, cfg.blockScreenshots)
            .putInt(KEY_MAX_FAILED_WIPE, cfg.maxFailedUnlocksBeforeWipe)
            .putInt(KEY_INACTIVITY_WIPE_DAYS, cfg.inactivityWipeDays)
            .putInt(KEY_FAILED_COUNT, cfg.failedUnlockCount)
            .putLong(KEY_LAST_UNLOCKED_MS, cfg.lastUnlockedAtMs)
            .putLong(KEY_LAST_BG_MS, cfg.lastBackgroundedAtMs)
            .apply()
    }
}
