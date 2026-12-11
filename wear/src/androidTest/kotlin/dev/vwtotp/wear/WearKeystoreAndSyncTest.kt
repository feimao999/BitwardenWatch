package dev.vwtotp.wear

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.vwtotp.core.BitwardenCrypto
import dev.vwtotp.core.PairingPayload
import dev.vwtotp.core.TokenResult
import dev.vwtotp.core.TotpGenerator
import dev.vwtotp.core.VaultwardenClient
import dev.vwtotp.core.WearPaths
import kotlinx.coroutines.runBlocking
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.URI
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class WearKeystoreAndSyncTest {
    @Test
    fun fullSsoRefreshSyncAndKeystorePersistenceOnWearOs5() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val serverUrl = "http://127.0.0.1:8899"
        val email = "alice@example.com"
        val masterPass = "TestMasterPassword123!"
        val redirectUri = "http://localhost:8065"

        val client = VaultwardenClient()
        val authReq = client.buildDirectAuthorizeRequest(serverUrl, redirectUri = redirectUri)

        // Follow authorize -> mock Authentik -> oidc-signin -> stop at localhost:8065 redirect
        val cookieStore = mutableListOf<Cookie>()
        val noRedirectHttp = OkHttpClient.Builder()
            .followRedirects(false)
            .cookieJar(object : CookieJar {
                override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                    cookieStore.addAll(cookies)
                }

                override fun loadForRequest(url: HttpUrl): List<Cookie> = cookieStore.toList()
            })
            .build()

        var nextUrl = authReq.authorizeUrl
        var finalRedirect: String? = null
        repeat(6) {
            noRedirectHttp.newCall(Request.Builder().url(nextUrl).get().build()).execute().use { resp ->
                val loc = resp.header("Location") ?: error("Expected redirect, got HTTP ${resp.code}")
                if (loc.startsWith(redirectUri)) {
                    finalRedirect = loc
                    return@repeat
                }
                nextUrl = if (loc.startsWith("http")) loc else "$serverUrl$loc"
            }
        }
        val callbackUri = URI(requireNotNull(finalRedirect) { "Did not reach localhost redirect" })
        val params = callbackUri.rawQuery.split('&').associate {
            val idx = it.indexOf('=')
            it.substring(0, idx) to it.substring(idx + 1)
        }
        assertEquals(authReq.state, params["state"])
        val code = requireNotNull(params["code"])
        val deviceId = UUID.randomUUID().toString()

        // Step 1: Exchange code -> must challenge 2FA TOTP (provider 0)
        val firstRes = client.exchangeSsoCode(
            serverUrl = serverUrl,
            code = code,
            codeVerifier = authReq.codeVerifier,
            redirectUri = redirectUri,
            deviceIdentifier = deviceId,
            clientId = authReq.clientId,
        )
        assertTrue("Expected 2FA challenge, got $firstRes", firstRes is TokenResult.TwoFactorRequired)
        assertTrue(0 in (firstRes as TokenResult.TwoFactorRequired).providers)

        // Step 2: Submit 2FA code -> receives refresh_token + encrypted Key
        val secondRes = client.exchangeSsoCode(
            serverUrl = serverUrl,
            code = code,
            codeVerifier = authReq.codeVerifier,
            redirectUri = redirectUri,
            deviceIdentifier = deviceId,
            clientId = authReq.clientId,
            twoFactorToken = "123456",
            twoFactorProvider = 0,
        )
        assertTrue("Expected TokenResult.Success, got $secondRes", secondRes is TokenResult.Success)
        val token = (secondRes as TokenResult.Success).token

        // Step 3: Derive MasterKey & unwrap UserKey
        val masterKey = BitwardenCrypto.deriveMasterKey(
            password = masterPass,
            email = email,
            kdf = token.kdf,
            iterations = token.kdfIterations,
        )
        val stretched = BitwardenCrypto.stretchMasterKey(masterKey)
        val userKey = BitwardenCrypto.decryptUserKey(token.protectedKey!!, stretched)

        // Step 4: Save credentials into real Wear OS Android Keystore
        val store = SecureVaultStore(context)
        store.clearAll()
        store.saveCredentials(
            PairingPayload(
                serverUrl = serverUrl,
                email = email,
                refreshToken = token.refreshToken!!,
                userKeyBase64 = userKey.toBase64(),
                deviceIdentifier = deviceId,
                clientId = WearPaths.DEFAULT_SSO_CLIENT_ID,
            ),
        )
        userKey.wipe()

        // Step 5: Watch independently refreshes access_token & syncs via VaultSyncRepository
        val syncRes = VaultSyncRepository.syncNow(context)
        assertTrue("Expected SyncResult.Success, got $syncRes", syncRes is SyncResult.Success)
        assertEquals(4, (syncRes as SyncResult.Success).count)

        val cache = store.loadCache()
        val sorted = cache.sortedAccounts()
        assertEquals(4, sorted.size)
        // Favorites (Cloudflare, GitHub) sorted ahead of non-favorites (Google, Steam)
        assertEquals(listOf("Cloudflare", "GitHub", "Google", "Steam"), sorted.map { it.name })
        // Verify every synced item generates a valid live TOTP code
        for (acct in sorted) {
            val codeObj = TotpGenerator.generate(TotpGenerator.parse(acct.totpRaw))
            assertTrue(codeObj.code.length in 5..8)
        }
    }
}
