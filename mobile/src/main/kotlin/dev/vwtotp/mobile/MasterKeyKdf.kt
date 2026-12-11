package dev.vwtotp.mobile

import dev.vwtotp.core.BitwardenCrypto
import dev.vwtotp.core.BitwardenDecryptionException
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.generators.PKCS5S2ParametersGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.KeyParameter
import java.security.MessageDigest

/** Full Bitwarden master-key KDF (PBKDF2-SHA256 + Argon2id), scoped to :mobile so :wear avoids BouncyCastle. */
object MasterKeyKdf {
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
                BitwardenCrypto.KDF_PBKDF2_SHA256 -> {
                    val gen = PKCS5S2ParametersGenerator(SHA256Digest())
                    gen.init(passwordBytes, normalizedEmailBytes, iterations)
                    (gen.generateDerivedMacParameters(256) as KeyParameter).key
                }
                BitwardenCrypto.KDF_ARGON2ID -> {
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
}
