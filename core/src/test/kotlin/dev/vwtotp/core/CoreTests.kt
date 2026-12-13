package dev.vwtotp.core

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.spec.MGF1ParameterSpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource

class BitwardenCryptoTest {
    @Test
    fun pbkdf2StretchAndUserKeyRoundtrip() {
        val masterKey = BitwardenCrypto.derivePbkdf2MasterKey(
            password = "my-secret-password-中文!",
            email = "User@Example.COM ",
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

    @Test
    fun parsesLenientOtpauthWithSpacesUnicodeAndFormatting() {
        val nintendo = TotpGenerator.parse(
            "otpauth://totp/Nintendo Account:richard@example.com?secret=JBSW Y3DP-EHPK=3PXP&issuer=Nintendo Account&digits=6&period=30",
        )
        assertEquals(TotpAlgorithm.SHA1, nintendo.algorithm)
        assertEquals("282760", TotpGenerator.generate(nintendo, 0L).code)

        val unicodeAndHyphenAlg = TotpGenerator.parse(
            "otpauth://totp/亚马逊 (日本) 100%:alice?secret=jbswy3dpehpk3pxp&algorithm=SHA-256&digits=8&period=60",
        )
        assertEquals(TotpAlgorithm.SHA256, unicodeAndHyphenAlg.algorithm)
        assertEquals(8, unicodeAndHyphenAlg.digits)
        assertEquals(60, unicodeAndHyphenAlg.periodSeconds)

        val multiline = TotpGenerator.parse("  JBSW\tY3DP\nEHPK-3PXP==  ")
        assertEquals("282760", TotpGenerator.generate(multiline, 0L).code)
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
              "id": "c4b-archived",
              "organizationId": null,
              "name": "${enc("Archived")}",
              "archivedDate": "2026-04-01T00:00:00Z",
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
    fun decryptsPerCipherKeyAndOrganizationKeyItems() {
        val userKey = SymmetricKey(ByteArray(32) { (it + 1).toByte() }, ByteArray(32) { (it + 2).toByte() })
        val personalCipherKey = SymmetricKey(ByteArray(32) { (it + 10).toByte() }, ByteArray(32) { (it + 20).toByte() })
        val orgKey = SymmetricKey(ByteArray(32) { (it + 30).toByte() }, ByteArray(32) { (it + 40).toByte() })
        val orgCipherKey = SymmetricKey(ByteArray(32) { (it + 50).toByte() }, ByteArray(32) { (it + 60).toByte() })

        // Generate RSA-2048 keypair to test Bitwarden org key wrapping (EncString type 4: RSA-OAEP-SHA1)
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val encPrivateKey = BitwardenCrypto.encryptBytes(kp.private.encoded, userKey)
        val rsaCipher = Cipher.getInstance("RSA/ECB/OAEPPadding").apply {
            init(
                Cipher.ENCRYPT_MODE,
                kp.public,
                OAEPParameterSpec("SHA-1", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT),
            )
        }
        val encOrgKey = "4." + Base64.getEncoder().encodeToString(rsaCipher.doFinal(orgKey.toCombinedBytes()))

        val encPersonalCipherKey = BitwardenCrypto.encryptBytes(personalCipherKey.toCombinedBytes(), userKey)
        val encOrgCipherKey = BitwardenCrypto.encryptBytes(orgCipherKey.toCombinedBytes(), orgKey)

        val syncJson = """
        {
          "profile": {
            "privateKey": "$encPrivateKey",
            "organizations": [
              {"id": "org-1", "key": "$encOrgKey"}
            ]
          },
          "ciphers": [
            {
              "id": "c-per-cipher",
              "organizationId": null,
              "key": "$encPersonalCipherKey",
              "name": "${BitwardenCrypto.encryptString("amazon.co.jp", personalCipherKey)}",
              "login": {
                "username": "${BitwardenCrypto.encryptString("alice@example.com", personalCipherKey)}",
                "totp": "${BitwardenCrypto.encryptString("otpauth://totp/Nintendo Account:alice?secret=JBSWY3DPEHPK3PXP", personalCipherKey)}",
                "uris": [{"uri": "${BitwardenCrypto.encryptString("https://www.amazon.co.jp", personalCipherKey)}"}]
              }
            },
            {
              "id": "c-org-legacy",
              "organizationId": "org-1",
              "name": "${BitwardenCrypto.encryptString("SharedTeam", orgKey)}",
              "login": {
                "username": "${BitwardenCrypto.encryptString("team@example.com", orgKey)}",
                "totp": "${BitwardenCrypto.encryptString("JBSWY3DPEHPK3PXP", orgKey)}"
              }
            },
            {
              "id": "c-org-per-cipher",
              "organizationId": "org-1",
              "key": "$encOrgCipherKey",
              "name": "${BitwardenCrypto.encryptString("SharedModern", orgCipherKey)}",
              "login": {
                "username": "${BitwardenCrypto.encryptString("ops@example.com", orgCipherKey)}",
                "totp": "${BitwardenCrypto.encryptString("JBSWY3DPEHPK3PXP", orgCipherKey)}"
              }
            }
          ]
        }
        """.trimIndent()

        val client = VaultwardenClient()
        val accounts = client.parseSyncJson("https://vault.example.com", syncJson, userKey)
        assertEquals(3, accounts.size)

        val amazon = accounts.first { it.id == "c-per-cipher" }
        assertEquals("amazon.co.jp", amazon.name)
        assertEquals("alice@example.com", amazon.username)
        assertEquals("https://vault.example.com/icons/www.amazon.co.jp/icon.png", amazon.iconUrl)

        val sharedLegacy = accounts.first { it.id == "c-org-legacy" }
        assertEquals("SharedTeam", sharedLegacy.name)

        val sharedModern = accounts.first { it.id == "c-org-per-cipher" }
        assertEquals("SharedModern", sharedModern.name)
    }

    @Test
    fun fetchesAndNormalizesRevisionDate() = runBlocking {
        var status = 200
        var body = "1765500000123"
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/accounts/revision-date") { ex ->
            val bytes = body.toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(status, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val client = VaultwardenClient()
            assertEquals("1765500000123", client.fetchRevisionDate(base, "tok"))

            body = "\"1765500099999\""
            assertEquals("1765500099999", client.fetchRevisionDate(base, "tok"))

            status = 404
            body = "Not Found"
            assertNull(client.fetchRevisionDate(base, "tok"))
        } finally {
            server.stop(0)
        }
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
