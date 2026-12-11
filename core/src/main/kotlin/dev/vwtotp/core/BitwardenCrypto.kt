package dev.vwtotp.core

import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.generators.PKCS5S2ParametersGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.KeyParameter
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class BitwardenDecryptionException(message: String, cause: Throwable? = null) : Exception(message, cause)

class SymmetricKey(
    val encKey: ByteArray,
    val macKey: ByteArray,
) {
    init {
        require(encKey.size == 32) { "encKey must be 32 bytes" }
        require(macKey.size == 32) { "macKey must be 32 bytes" }
    }

    fun toCombinedBytes(): ByteArray = encKey + macKey

    fun toBase64(): String = Base64.getEncoder().encodeToString(toCombinedBytes())

    fun wipe() {
        encKey.fill(0)
        macKey.fill(0)
    }

    companion object {
        fun fromCombinedBytes(bytes: ByteArray): SymmetricKey {
            if (bytes.size != 64) {
                throw BitwardenDecryptionException("Expected 64-byte symmetric key, got ${bytes.size}")
            }
            return SymmetricKey(bytes.copyOfRange(0, 32), bytes.copyOfRange(32, 64))
        }

        fun fromBase64(b64: String): SymmetricKey = fromCombinedBytes(Base64.getDecoder().decode(b64))
    }
}

object BitwardenCrypto {
    const val KDF_PBKDF2_SHA256 = 0
    const val KDF_ARGON2ID = 1

    private val secureRandom = SecureRandom()

    fun deriveMasterKey(
        password: String,
        email: String,
        kdf: Int,
        iterations: Int,
        memoryMb: Int? = null,
        parallelism: Int? = null,
    ): ByteArray {
        val passwordBytes = password.toByteArray(Charsets.UTF_8)
        val normalizedEmailBytes = email.trim().lowercase().toByteArray(Charsets.UTF_8)
        return try {
            when (kdf) {
                KDF_PBKDF2_SHA256 -> {
                    val gen = PKCS5S2ParametersGenerator(SHA256Digest())
                    gen.init(passwordBytes, normalizedEmailBytes, iterations)
                    (gen.generateDerivedMacParameters(256) as KeyParameter).key
                }
                KDF_ARGON2ID -> {
                    val saltHash = MessageDigest.getInstance("SHA-256").digest(normalizedEmailBytes)
                    val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                        .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                        .withSalt(saltHash)
                        .withIterations(iterations)
                        .withMemoryAsKB((memoryMb ?: 64) * 1024)
                        .withParallelism(parallelism ?: 4)
                        .build()
                    val gen = Argon2BytesGenerator()
                    gen.init(params)
                    ByteArray(32).also { out -> gen.generateBytes(passwordBytes, out) }
                }
                else -> throw BitwardenDecryptionException("Unsupported KDF type: $kdf")
            }
        } finally {
            passwordBytes.fill(0)
        }
    }

    /** Bitwarden uses HKDF-Expand (SHA-256) directly with masterKey as PRK (no Extract step). */
    fun stretchMasterKey(masterKey: ByteArray): SymmetricKey {
        val enc = hkdfExpandSha256(masterKey, "enc".toByteArray(Charsets.UTF_8), 32)
        val mac = hkdfExpandSha256(masterKey, "mac".toByteArray(Charsets.UTF_8), 32)
        return SymmetricKey(enc, mac)
    }

    fun decryptUserKey(protectedKey: String, stretchedMasterKey: SymmetricKey): SymmetricKey {
        val raw = decryptBytes(protectedKey, stretchedMasterKey)
        return when (raw.size) {
            64 -> SymmetricKey.fromCombinedBytes(raw)
            32 -> SymmetricKey(raw, ByteArray(32))
            else -> throw BitwardenDecryptionException("Unexpected decrypted user key length: ${raw.size}")
        }
    }

    fun decryptString(encString: String, key: SymmetricKey): String =
        decryptBytes(encString, key).toString(Charsets.UTF_8)

    fun decryptBytes(encString: String, key: SymmetricKey): ByteArray {
        val dotIndex = encString.indexOf('.')
        if (dotIndex <= 0) throw BitwardenDecryptionException("Invalid EncString format")
        val type = encString.substring(0, dotIndex).toIntOrNull()
            ?: throw BitwardenDecryptionException("Invalid EncString type")
        val parts = encString.substring(dotIndex + 1).split('|')

        val decoder = Base64.getDecoder()
        return when (type) {
            2 -> {
                if (parts.size < 3) throw BitwardenDecryptionException("EncString type 2 requires iv|ct|mac")
                val iv = decoder.decode(parts[0])
                val ct = decoder.decode(parts[1])
                val mac = decoder.decode(parts[2])
                val computed = hmacSha256(key.macKey, iv + ct)
                if (!MessageDigest.isEqual(computed, mac)) {
                    throw BitwardenDecryptionException("MAC verification failed (wrong password or corrupted data)")
                }
                aesCbcDecrypt(ct, key.encKey, iv)
            }
            0 -> {
                if (parts.size < 2) throw BitwardenDecryptionException("EncString type 0 requires iv|ct")
                val iv = decoder.decode(parts[0])
                val ct = decoder.decode(parts[1])
                aesCbcDecrypt(ct, key.encKey, iv)
            }
            else -> throw BitwardenDecryptionException("Unsupported EncString type: $type")
        }
    }

    fun encryptString(plaintext: String, key: SymmetricKey): String =
        encryptBytes(plaintext.toByteArray(Charsets.UTF_8), key)

    fun encryptBytes(plaintext: ByteArray, key: SymmetricKey): String {
        val iv = ByteArray(16).also { secureRandom.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key.encKey, "AES"), IvParameterSpec(iv))
        val ct = cipher.doFinal(plaintext)
        val mac = hmacSha256(key.macKey, iv + ct)
        val encoder = Base64.getEncoder()
        return "2.${encoder.encodeToString(iv)}|${encoder.encodeToString(ct)}|${encoder.encodeToString(mac)}"
    }

    private fun aesCbcDecrypt(ct: ByteArray, encKey: ByteArray, iv: ByteArray): ByteArray {
        return try {
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(encKey, "AES"), IvParameterSpec(iv))
            cipher.doFinal(ct)
        } catch (e: Exception) {
            throw BitwardenDecryptionException("AES-CBC decryption failed", e)
        }
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    private fun hkdfExpandSha256(prk: ByteArray, info: ByteArray, length: Int): ByteArray {
        val hashLen = 32
        val n = (length + hashLen - 1) / hashLen
        val result = ByteArray(length)
        var prev = ByteArray(0)
        var offset = 0
        for (i in 1..n) {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            mac.update(prev)
            mac.update(info)
            mac.update(i.toByte())
            prev = mac.doFinal()
            val copyLen = minOf(hashLen, length - offset)
            System.arraycopy(prev, 0, result, offset, copyLen)
            offset += copyLen
        }
        return result
    }
}
