package org.scytale.app.bridge

import android.content.Context
import org.scytale.app.logging.ScytaleLog
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight JNI bridge registering Android's `JavaVM` and `ApplicationContext` with
 * Iroh 1.7.0's `n0-dns-resolver` (`ndk_context`) before any `iroh::Endpoint` is created.
 *
 * Without this, Android's active network DNS servers (including carrier DNS64 on IPv6-only
 * cellular networks) cannot be read from `ConnectivityManager.getLinkProperties()`.
 */
object ScytaleAndroidJni {
    private const val TAG = "ScytaleJni"
    private val initialized = AtomicBoolean(false)

    @Volatile
    private var libraryLoaded = false

    fun initContext(context: Context) {
        if (!initialized.compareAndSet(false, true)) return
        runCatching {
            if (!libraryLoaded) {
                System.loadLibrary("scytale_ffi")
                libraryLoaded = true
            }
            nativeInitContext(context.applicationContext)
            ScytaleLog.i(TAG, "Registered Android JNI context for Iroh system DNS")
        }.onFailure { err ->
            initialized.set(false)
            ScytaleLog.w(TAG, "Failed to register Android JNI DNS context: ${err.message}")
        }
    }

    @JvmStatic
    private external fun nativeInitContext(applicationContext: Context)
}
