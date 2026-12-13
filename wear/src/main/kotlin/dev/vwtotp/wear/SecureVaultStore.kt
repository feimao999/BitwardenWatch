package dev.vwtotp.wear

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import dev.vwtotp.core.PairingPayload
import dev.vwtotp.core.TotpAccount
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@Serializable
data class VaultCache(
    val accounts: List<TotpAccount> = emptyList(),
    val pinnedIds: Set<String> = emptySet(),
    val lastSyncEpochMs: Long = 0L,
    val lastRevisionDate: String? = null,
) {
    fun sortedAccounts(): List<TotpAccount> = accounts.sortedWith(
        compareByDescending<TotpAccount> { it.id in pinnedIds }
            .thenByDescending { it.favorite }
            .thenBy { it.name.lowercase() }
            .thenBy { it.username.lowercase() },
    )
}

object VaultStoreEvents {
    private val _version = MutableStateFlow(0L)
    val version: StateFlow<Long> = _version.asStateFlow()

    fun notifyChanged() {
        _version.value = System.currentTimeMillis()
    }
}

class SecureVaultStore(private val context: Context) {
    private val json = Json { ignoreUnknownKeys = true }
    private val credsFile = File(context.filesDir, "credentials.enc")
    private val cacheFile = File(context.filesDir, "vault_cache.enc")

    @Synchronized
    fun saveCredentials(payload: PairingPayload) {
        writeEncrypted(credsFile, json.encodeToString(payload).toByteArray(Charsets.UTF_8))
        VaultStoreEvents.notifyChanged()
    }

    @Synchronized
    fun loadCredentials(): PairingPayload? {
        val bytes = readEncrypted(credsFile) ?: return null
        return runCatching { json.decodeFromString<PairingPayload>(bytes.toString(Charsets.UTF_8)) }.getOrNull()
    }

    @Synchronized
    fun saveCache(cache: VaultCache) {
        writeEncrypted(cacheFile, json.encodeToString(cache).toByteArray(Charsets.UTF_8))
        VaultStoreEvents.notifyChanged()
    }

    @Synchronized
    fun loadCache(): VaultCache {
        val bytes = readEncrypted(cacheFile) ?: return VaultCache()
        return runCatching { json.decodeFromString<VaultCache>(bytes.toString(Charsets.UTF_8)) }.getOrDefault(VaultCache())
    }

    @Synchronized
    fun togglePin(accountId: String): VaultCache {
        val current = loadCache()
        val updatedPins = if (accountId in current.pinnedIds) {
            current.pinnedIds - accountId
        } else {
            current.pinnedIds + accountId
        }
        val updated = current.copy(pinnedIds = updatedPins)
        saveCache(updated)
        return updated
    }

    @Synchronized
    fun clearAll() {
        credsFile.delete()
        cacheFile.delete()
        VaultStoreEvents.notifyChanged()
    }

    private fun writeEncrypted(target: File, plaintext: ByteArray) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext)

        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.outputStream().use { out ->
            out.write(iv.size)
            out.write(iv)
            out.write(ciphertext)
        }
        if (!tmp.renameTo(target)) {
            target.writeBytes(tmp.readBytes())
            tmp.delete()
        }
    }

    private fun readEncrypted(target: File): ByteArray? {
        if (!target.exists()) return null
        return runCatching {
            val raw = target.readBytes()
            if (raw.size < 2) return null
            val ivLen = raw[0].toInt() and 0xFF
            if (raw.size <= 1 + ivLen) return null
            val iv = raw.copyOfRange(1, 1 + ivLen)
            val ct = raw.copyOfRange(1 + ivLen, raw.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(128, iv))
            cipher.doFinal(ct)
        }.getOrNull()
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }

        val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGen.init(spec)
        return keyGen.generateKey()
    }

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "vw_totp_master_aes_gcm"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
