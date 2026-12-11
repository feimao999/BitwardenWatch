package dev.vwtotp.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

class BitwardenCryptoTest {
    @Test
    fun pbkdf2StretchAndUserKeyRoundtrip() {
        val masterKey = BitwardenCrypto.deriveMasterKey(
            password = "my-secret-password-中文!",
            email = "User@Example.COM ",
            kdf = BitwardenCrypto.KDF_PBKDF2_SHA256,
            iterations = 1000,
        )
        assertEquals(32, masterKey.size)
        val stretched = BitwardenCrypto.stretchMasterKey(masterKey)

        val userKey = SymmetricKey(ByteArray(32) { it.toByte() }, ByteArray(32) { (it + 32).toByte() })
        val protectedKey = BitwardenCrypto.encryptBytes(userKey.toCombinedBytes(), stretched)

        val decrypted = BitwardenCrypto.decryptUserKey(protectedKey, stretched)
        assertEquals(userKey.toBase64(), decrypted.toBase64())

        val secret = "otpauth://totp/GitHub:alice?secret=JBSWY3DPEHPK3PXP"
        val encrypted = BitwardenCrypto.encryptString(secret, decrypted)
        assertEquals(secret, BitwardenCrypto.decryptString(encrypted, decrypted))
    }

    @Test
    fun argon2idDerivationWorks() {
        val masterKey = BitwardenCrypto.deriveMasterKey(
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

    @Test
    fun wrongKeyFailsMacCheck() {
        val rng = SecureRandom()
        val key1 = SymmetricKey(ByteArray(32).also { rng.nextBytes(it) }, ByteArray(32).also { rng.nextBytes(it) })
        val key2 = SymmetricKey(ByteArray(32).also { rng.nextBytes(it) }, ByteArray(32).also { rng.nextBytes(it) })
        val enc = BitwardenCrypto.encryptString("sensitive", key1)
        assertThrows(BitwardenDecryptionException::class.java) {
            BitwardenCrypto.decryptString(enc, key2)
        }
    }
}

class TotpGeneratorTest {
    // Official RFC 6238 test vectors (Appendix B)
    private val rfcSha1Secret = "12345678901234567890".toByteArray(Charsets.US_ASCII)
    private val rfcSha256Secret = "12345678901234567890123456789012".toByteArray(Charsets.US_ASCII)
    private val rfcSha512Secret =
        "1234567890123456789012345678901234567890123456789012345678901234".toByteArray(Charsets.US_ASCII)

    @Test
    fun rfc6238VectorsMatchExactly() {
        assertEquals(
            "94287082",
            TotpGenerator.generate(TotpSpec(rfcSha1Secret, TotpAlgorithm.SHA1, 8, 30), 59L).code,
        )
        assertEquals(
            "46119246",
            TotpGenerator.generate(TotpSpec(rfcSha256Secret, TotpAlgorithm.SHA256, 8, 30), 59L).code,
        )
        assertEquals(
            "90693936",
            TotpGenerator.generate(TotpSpec(rfcSha512Secret, TotpAlgorithm.SHA512, 8, 30), 59L).code,
        )
        assertEquals(
            "07081804",
            TotpGenerator.generate(TotpSpec(rfcSha1Secret, TotpAlgorithm.SHA1, 8, 30), 1111111109L).code,
        )
    }

    @Test
    fun parsesOtpauthRawBase32AndSteam() {
        val otpauth = TotpGenerator.parse("otpauth://totp/Example:user?secret=JBSWY3DPEHPK3PXP&algorithm=SHA256&digits=8&period=60")
        assertEquals(TotpAlgorithm.SHA256, otpauth.algorithm)
        assertEquals(8, otpauth.digits)
        assertEquals(60, otpauth.periodSeconds)

        val raw = TotpGenerator.parse("jbsw y3dp ehpk 3pxp")
        assertEquals(TotpAlgorithm.SHA1, raw.algorithm)
        assertEquals(6, raw.digits)
        assertEquals(30, raw.periodSeconds)
        assertEquals("282760", TotpGenerator.generate(raw, 0L).code)

        val steam = TotpGenerator.parse("steam://JBSWY3DPEHPK3PXP")
        val steamCode = TotpGenerator.generate(steam, 1700000000L)
        assertEquals(5, steamCode.code.length)
        assertTrue(steamCode.code.all { it in "23456789BCDFGHJKMNPQRTVWXY" })
    }
}

class VaultwardenSyncParsingTest {
    @Test
    fun extractsOnlyPersonalActiveTotpItemsAndFaviconHost() {
        val key = SymmetricKey(ByteArray(32) { 1 }, ByteArray(32) { 2 })
        val enc = { s: String -> BitwardenCrypto.encryptString(s, key) }

        val syncJson = """
        {
          "ciphers": [
            {
              "id": "c1",
              "organizationId": null,
              "name": "${enc("GitHub")}",
              "favorite": true,
              "deletedDate": null,
              "login": {
                "username": "${enc("alice")}",
                "password": "${enc("should-be-ignored")}",
                "totp": "${enc("JBSWY3DPEHPK3PXP")}",
                "uris": [{"uri": "${enc("https://github.com/login")}"}]
              }
            },
            {
              "id": "c2-no-totp",
              "organizationId": null,
              "name": "${enc("NoTotp")}",
              "login": {"username": "${enc("bob")}", "totp": null}
            },
            {
              "id": "c3-org",
              "organizationId": "org-1",
              "name": "${enc("OrgItem")}",
              "login": {"totp": "${enc("JBSWY3DPEHPK3PXP")}"}
            },
            {
              "id": "c4-deleted",
              "organizationId": null,
              "name": "${enc("Deleted")}",
              "deletedDate": "2026-01-01T00:00:00Z",
              "login": {"totp": "${enc("JBSWY3DPEHPK3PXP")}"}
            },
            {
              "id": "c5-androidapp-uri",
              "organizationId": null,
              "name": "${enc("AppOnly")}",
              "login": {
                "totp": "${enc("JBSWY3DPEHPK3PXP")}",
                "uris": [{"uri": "${enc("androidapp://com.example.app")}"}]
              }
            }
          ]
        }
        """.trimIndent()

        val client = VaultwardenClient()
        val accounts = client.parseSyncJson("https://vault.example.com/", syncJson, key)
        assertEquals(2, accounts.size)

        val github = accounts.first { it.id == "c1" }
        assertEquals("GitHub", github.name)
        assertEquals("alice", github.username)
        assertTrue(github.favorite)
        assertEquals("https://vault.example.com/icons/github.com/icon.png", github.iconUrl)

        val appOnly = accounts.first { it.id == "c5-androidapp-uri" }
        assertNull(appOnly.iconUrl)
    }

    @Test
    fun buildsDirectAuthorizeUrlWithPkceAndLoopback() {
        val client = VaultwardenClient()
        val req = client.buildDirectAuthorizeRequest("https://vault.example.com/", "http://localhost:8065")
        assertTrue(req.authorizeUrl.startsWith("https://vault.example.com/identity/connect/authorize?"))
        assertTrue(req.authorizeUrl.contains("client_id=cli"))
        assertTrue(req.authorizeUrl.contains("redirect_uri=http%3A%2F%2Flocalhost%3A8065"))
        assertTrue(req.authorizeUrl.contains("code_challenge_method=S256"))
        assertEquals("cli", req.clientId)
    }
}
