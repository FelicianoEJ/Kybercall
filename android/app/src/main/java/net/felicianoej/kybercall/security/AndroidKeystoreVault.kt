package net.felicianoej.kybercall.security

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.kybercallSecurityDataStore by preferencesDataStore(name = "kybercall_vault_bootstrap")

/**
 * Hardware-backed Android Keystore wrapper that generates and seals a random 256-bit
 * SQLCipher master key using StrongBox (when available) or TEE AES-256-GCM.
 *
 * Callers MUST zeroize the returned [ByteArray] immediately after passing it to Rust
 * `KybercallEngine.open(...)`.
 */
class AndroidKeystoreVault(private val context: Context) {

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val MASTER_KEY_ALIAS = "net.felicianoej.kybercall.vault.kek.v1"
        private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val VAULT_KEY_BYTES = 32

        private val KEY_WRAPPED_DB_KEY = stringPreferencesKey("wrapped_sqlcipher_key_b64")
        private val KEY_WRAPPED_IV = stringPreferencesKey("wrapped_sqlcipher_iv_b64")
        private val KEY_ONBOARDING_COMPLETE = booleanPreferencesKey("onboarding_complete")
        private val KEY_ALWAYS_REACHABLE = booleanPreferencesKey("always_reachable_enabled")
    }

    /**
     * Loads the unwrapped 32-byte SQLCipher vault key, or generates and seals a fresh
     * cryptographically random key on first launch.
     */
    suspend fun getOrCreateVaultKey(): ByteArray {
        val prefs = context.kybercallSecurityDataStore.data.first()
        val wrappedB64 = prefs[KEY_WRAPPED_DB_KEY]
        val ivB64 = prefs[KEY_WRAPPED_IV]

        if (wrappedB64 != null && ivB64 != null) {
            val wrapped = Base64.decode(wrappedB64, Base64.NO_WRAP)
            val iv = Base64.decode(ivB64, Base64.NO_WRAP)
            return unwrapKey(wrapped, iv)
        }

        val freshKey = ByteArray(VAULT_KEY_BYTES)
        SecureRandom().nextBytes(freshKey)
        val (wrapped, iv) = wrapKey(freshKey)

        context.kybercallSecurityDataStore.edit { mutable ->
            mutable[KEY_WRAPPED_DB_KEY] = Base64.encodeToString(wrapped, Base64.NO_WRAP)
            mutable[KEY_WRAPPED_IV] = Base64.encodeToString(iv, Base64.NO_WRAP)
        }
        return freshKey
    }

    suspend fun isOnboardingComplete(): Boolean {
        return context.kybercallSecurityDataStore.data.first()[KEY_ONBOARDING_COMPLETE] ?: false
    }

    suspend fun setOnboardingComplete(complete: Boolean) {
        context.kybercallSecurityDataStore.edit { it[KEY_ONBOARDING_COMPLETE] = complete }
    }

    suspend fun isAlwaysReachableEnabled(): Boolean {
        return context.kybercallSecurityDataStore.data.first()[KEY_ALWAYS_REACHABLE] ?: false
    }

    suspend fun setAlwaysReachableEnabled(enabled: Boolean) {
        context.kybercallSecurityDataStore.edit { it[KEY_ALWAYS_REACHABLE] = enabled }
    }

    fun isStrongBoxSupported(): Boolean {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
    }

    /**
     * Permanently destroys the hardware-backed StrongBox / TEE AES-256-GCM master KEK from
     * `AndroidKeyStore` and clears the wrapped SQLCipher bootstrap DataStore metadata.
     * After this call, any previous SQLCipher ciphertext is cryptographically unrecoverable.
     */
    suspend fun destroyAllKeysAndMetadata() {
        runCatching {
            val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            if (keyStore.containsAlias(MASTER_KEY_ALIAS)) {
                keyStore.deleteEntry(MASTER_KEY_ALIAS)
            }
        }
        runCatching {
            context.kybercallSecurityDataStore.edit { it.clear() }
        }
    }

    private fun getOrCreateKeystoreSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = keyStore.getKey(MASTER_KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        return try {
            generateKeystoreKey(useStrongBox = isStrongBoxSupported())
        } catch (_: Exception) {
            // Fall back cleanly to hardware TEE Keystore if StrongBox rejects key generation.
            generateKeystoreKey(useStrongBox = false)
        }
    }

    private fun generateKeystoreKey(useStrongBox: Boolean): SecretKey {
        val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val specBuilder = KeyGenParameterSpec.Builder(
            MASTER_KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)

        if (useStrongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            specBuilder.setIsStrongBoxBacked(true)
        }

        keyGen.init(specBuilder.build())
        return keyGen.generateKey()
    }

    private fun wrapKey(rawKey: ByteArray): Pair<ByteArray, ByteArray> {
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKeystoreSecretKey())
        val ciphertext = cipher.doFinal(rawKey)
        return ciphertext to cipher.iv
    }

    private fun unwrapKey(wrapped: ByteArray, iv: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            getOrCreateKeystoreSecretKey(),
            GCMParameterSpec(GCM_TAG_BITS, iv)
        )
        return cipher.doFinal(wrapped)
    }
}
