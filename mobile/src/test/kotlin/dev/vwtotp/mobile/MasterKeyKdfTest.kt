package dev.vwtotp.mobile

import dev.vwtotp.core.BitwardenCrypto
import org.junit.Assert.assertEquals
import org.junit.Test

class MasterKeyKdfTest {
    @Test
    fun argon2idDerivationWorks() {
        val masterKey = MasterKeyKdf.deriveMasterKey(
            password = "argon2-test-password",
            email = "alice@example.com",
            kdf = BitwardenCrypto.KDF_ARGON2ID,
            iterations = 2,
            memoryMb = 16,
            parallelism = 2,
        )
        assertEquals(32, masterKey.size)
        val stretched = BitwardenCrypto.stretchMasterKey(masterKey)
        val encrypted = BitwardenCrypto.encryptString("hello", stretched)
        assertEquals("hello", BitwardenCrypto.decryptString(encrypted, stretched))
    }
}
