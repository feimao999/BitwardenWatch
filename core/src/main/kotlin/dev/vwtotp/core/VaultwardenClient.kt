package dev.vwtotp.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit

data class SsoAuthRequest(
    val authorizeUrl: String,
    val state: String,
    val codeVerifier: String,
    val redirectUri: String,
    val clientId: String,
)

@Serializable
data class TokenSuccess(
    @SerialName("access_token") val accessToken: String,
    @SerialName("refresh_token") val refreshToken: String? = null,
    @SerialName("expires_in") val expiresIn: Int = 3600,
    @SerialName("Key") val protectedKey: String? = null,
    @SerialName("Kdf") val kdf: Int = BitwardenCrypto.KDF_PBKDF2_SHA256,
    @SerialName("KdfIterations") val kdfIterations: Int = 600000,
    @SerialName("KdfMemory") val kdfMemory: Int? = null,
    @SerialName("KdfParallelism") val kdfParallelism: Int? = null,
)

sealed interface TokenResult {
    data class Success(val token: TokenSuccess) : TokenResult
    data class TwoFactorRequired(val providers: List<Int>, val rawMessage: String? = null) : TokenResult
    data class Error(val message: String) : TokenResult
}

@Serializable
private data class SyncResponseDto(
    val profile: ProfileDto? = null,
    val ciphers: List<CipherDto> = emptyList(),
)

@Serializable
private data class ProfileDto(
    val privateKey: String? = null,
    val organizations: List<OrganizationDto> = emptyList(),
)

@Serializable
private data class OrganizationDto(
    val id: String,
    val key: String? = null,
)

@Serializable
private data class CipherDto(
    val id: String,
    val organizationId: String? = null,
    val type: Int = 1,
    val key: String? = null,
    val name: String? = null,
    val favorite: Boolean = false,
    val deletedDate: String? = null,
    val archivedDate: String? = null,
    val login: LoginDto? = null,
)

@Serializable
private data class LoginDto(
    val username: String? = null,
    val totp: String? = null,
    val uris: List<LoginUriDto>? = null,
)

@Serializable
private data class LoginUriDto(
    val uri: String? = null,
)

class VaultwardenClient(
    private val httpClient: OkHttpClient = defaultHttpClient(),
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val random = SecureRandom()

    fun normalizeServerUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        require(trimmed.isNotEmpty()) { "Server URL cannot be empty" }
        return if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            "https://$trimmed"
        }
    }

    /**
     * Builds a direct `/identity/connect/authorize` URL (bypassing Web Vault `#/sso` and SSO Identifier prompt).
     * Uses `client_id=desktop` + `http://localhost:<8065..8070>` as explicitly supported in Vaultwarden `src/sso.rs`,
     * avoiding any deep-link collision with the official Bitwarden Android app.
     */
    fun buildDirectAuthorizeRequest(
        serverUrl: String,
        redirectUri: String,
        clientId: String = WearPaths.DEFAULT_SSO_CLIENT_ID,
    ): SsoAuthRequest {
        val base = normalizeServerUrl(serverUrl)
        val verifierBytes = ByteArray(48).also { random.nextBytes(it) }
        val codeVerifier = base64Url(verifierBytes)
        val challengeHash = MessageDigest.getInstance("SHA-256")
            .digest(codeVerifier.toByteArray(Charsets.US_ASCII))
        val codeChallenge = base64Url(challengeHash)

        val stateBytes = ByteArray(24).also { random.nextBytes(it) }
        val state = base64Url(stateBytes)

        val enc = { v: String -> URLEncoder.encode(v, Charsets.UTF_8.name()) }
        val authorizeUrl = buildString {
            append(base)
            append("/identity/connect/authorize")
            append("?client_id=").append(enc(clientId))
            append("&redirect_uri=").append(enc(redirectUri))
            append("&response_type=code")
            append("&scope=").append(enc("api offline_access"))
            append("&state=").append(enc(state))
            append("&code_challenge=").append(enc(codeChallenge))
            append("&code_challenge_method=S256")
        }
        return SsoAuthRequest(
            authorizeUrl = authorizeUrl,
            state = state,
            codeVerifier = codeVerifier,
            redirectUri = redirectUri,
            clientId = clientId,
        )
    }

    suspend fun exchangeSsoCode(
        serverUrl: String,
        code: String,
        codeVerifier: String,
        redirectUri: String,
        deviceIdentifier: String,
        clientId: String = WearPaths.DEFAULT_SSO_CLIENT_ID,
        deviceName: String = "WearOS-TOTP",
        twoFactorToken: String? = null,
        twoFactorProvider: Int = 0,
    ): TokenResult = withContext(Dispatchers.IO) {
        val base = normalizeServerUrl(serverUrl)
        val form = FormBody.Builder()
            .add("grant_type", "authorization_code")
            .add("client_id", clientId)
            .add("code", code)
            .add("code_verifier", codeVerifier)
            .add("redirect_uri", redirectUri)
            .add("scope", "api offline_access")
            .add("deviceType", "0")
            .add("deviceIdentifier", deviceIdentifier)
            .add("deviceName", deviceName)
        if (!twoFactorToken.isNullOrBlank()) {
            form.add("twoFactorToken", twoFactorToken.trim())
            form.add("twoFactorProvider", twoFactorProvider.toString())
            form.add("twoFactorRemember", "1")
        }

        val request = Request.Builder()
            .url("$base/identity/connect/token")
            .applyBitwardenHeaders(clientId)
            .post(form.build())
            .build()

        executeTokenRequest(request)
    }

    suspend fun refreshAccessToken(
        serverUrl: String,
        refreshToken: String,
        deviceIdentifier: String,
        clientId: String = WearPaths.DEFAULT_SSO_CLIENT_ID,
        deviceName: String = "WearOS-TOTP",
    ): TokenResult = withContext(Dispatchers.IO) {
        val base = normalizeServerUrl(serverUrl)
        val form = FormBody.Builder()
            .add("grant_type", "refresh_token")
            .add("client_id", clientId)
            .add("refresh_token", refreshToken)
            .add("scope", "api offline_access")
            .add("deviceType", "0")
            .add("deviceIdentifier", deviceIdentifier)
            .add("deviceName", deviceName)
            .build()

        val request = Request.Builder()
            .url("$base/identity/connect/token")
            .applyBitwardenHeaders(clientId)
            .post(form)
            .build()

        executeTokenRequest(request)
    }

    /** Lightweight check for vault changes (returns server revision timestamp, or null if unavailable). */
    suspend fun fetchRevisionDate(
        serverUrl: String,
        accessToken: String,
    ): String? = withContext(Dispatchers.IO) {
        val base = normalizeServerUrl(serverUrl)
        val request = Request.Builder()
            .url("$base/api/accounts/revision-date")
            .applyBitwardenHeaders()
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()

        httpClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) return@withContext null
            resp.body?.string()?.trim()?.trim('"')?.takeIf { it.isNotBlank() && it != "null" }
        }
    }

    suspend fun syncTotpAccounts(
        serverUrl: String,
        accessToken: String,
        userKey: SymmetricKey,
    ): List<TotpAccount> = withContext(Dispatchers.IO) {
        val base = normalizeServerUrl(serverUrl)
        val request = Request.Builder()
            .url("$base/api/sync")
            .applyBitwardenHeaders()
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()

        httpClient.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("Sync failed (HTTP ${resp.code}): ${body.take(200)}")
            }
            parseSyncJson(base, body, userKey)
        }
    }

    /**
     * Parses Vaultwarden /api/sync JSON and extracts all active TOTP items, supporting:
     * - Legacy personal ciphers (encrypted directly with userKey)
     * - Modern per-cipher key encryption (`cipher.key`)
     * - Organization/shared ciphers (via `profile.privateKey` + `profile.organizations[].key`)
     */
    fun parseSyncJson(serverUrl: String, syncJson: String, userKey: SymmetricKey): List<TotpAccount> {
        val base = normalizeServerUrl(serverUrl)
        val sync = json.decodeFromString<SyncResponseDto>(syncJson)
        val orgKeys = decryptOrgKeys(sync.profile, userKey)
        val accounts = mutableListOf<TotpAccount>()

        try {
            for (cipher in sync.ciphers) {
                if (!cipher.deletedDate.isNullOrBlank()) continue
                if (!cipher.archivedDate.isNullOrBlank()) continue
                val encTotp = cipher.login?.totp?.takeIf { it.isNotBlank() } ?: continue

                val baseKey = if (cipher.organizationId == null) {
                    userKey
                } else {
                    orgKeys[cipher.organizationId] ?: continue
                }

                val perCipherKey = cipher.key?.takeIf { it.isNotBlank() }?.let { encKey ->
                    runCatching { BitwardenCrypto.decryptSymmetricKey(encKey, baseKey) }.getOrNull()
                        ?: continue
                }
                val itemKey = perCipherKey ?: baseKey

                try {
                    val totpRaw = runCatching { BitwardenCrypto.decryptString(encTotp, itemKey).trim() }
                        .getOrNull() ?: continue
                    // Skip malformed TOTP entries instead of failing the entire vault sync
                    if (runCatching { TotpGenerator.parse(totpRaw) }.isFailure) continue

                    val name = cipher.name?.let {
                        runCatching { BitwardenCrypto.decryptString(it, itemKey) }.getOrNull()
                    }?.takeIf { it.isNotBlank() } ?: "Unnamed"

                    val username = cipher.login.username?.let {
                        runCatching { BitwardenCrypto.decryptString(it, itemKey) }.getOrNull()
                    }.orEmpty()

                    val iconUrl = extractIconUrl(base, cipher.login.uris, itemKey)

                    accounts += TotpAccount(
                        id = cipher.id,
                        name = name,
                        username = username,
                        totpRaw = totpRaw,
                        favorite = cipher.favorite,
                        iconUrl = iconUrl,
                    )
                } finally {
                    perCipherKey?.wipe()
                }
            }
        } finally {
            orgKeys.values.forEach { it.wipe() }
        }
        return accounts
    }

    private fun decryptOrgKeys(profile: ProfileDto?, userKey: SymmetricKey): Map<String, SymmetricKey> {
        val encPrivateKey = profile?.privateKey?.takeIf { it.isNotBlank() } ?: return emptyMap()
        val orgs = profile.organizations
        if (orgs.isEmpty()) return emptyMap()

        val privateKeyDer = runCatching { BitwardenCrypto.decryptBytes(encPrivateKey, userKey) }
            .getOrNull() ?: return emptyMap()
        val result = mutableMapOf<String, SymmetricKey>()
        try {
            for (org in orgs) {
                val encOrgKey = org.key?.takeIf { it.isNotBlank() } ?: continue
                runCatching { BitwardenCrypto.decryptRsaSymmetricKey(encOrgKey, privateKeyDer) }
                    .getOrNull()
                    ?.let { result[org.id] = it }
            }
        } finally {
            privateKeyDer.fill(0)
        }
        return result
    }

    private fun extractIconUrl(baseServerUrl: String, uris: List<LoginUriDto>?, userKey: SymmetricKey): String? {
        if (uris.isNullOrEmpty()) return null
        for (item in uris) {
            val encUri = item.uri ?: continue
            val plainUri = runCatching { BitwardenCrypto.decryptString(encUri, userKey).trim() }.getOrNull()
                ?: continue
            val host = extractHost(plainUri) ?: continue
            return "$baseServerUrl/icons/$host/icon.png"
        }
        return null
    }

    private fun extractHost(rawUri: String): String? {
        if (rawUri.startsWith("androidapp://", ignoreCase = true)) return null
        val withScheme = if (rawUri.contains("://")) rawUri else "https://$rawUri"
        val host = runCatching { URI(withScheme).host }.getOrNull()?.lowercase()?.trim()
        return host?.takeIf { it.contains('.') && !it.contains('/') && !it.contains(' ') }
    }

    private fun executeTokenRequest(request: Request): TokenResult {
        return try {
            httpClient.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (resp.isSuccessful) {
                    val token = json.decodeFromString<TokenSuccess>(body)
                    return TokenResult.Success(token)
                }
                val parsed = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
                val providersObj = parsed?.get("TwoFactorProviders2") as? JsonObject
                if (providersObj != null && providersObj.isNotEmpty()) {
                    val providers = providersObj.keys.mapNotNull { it.toIntOrNull() }
                    val msg = parsed["error_description"]?.jsonPrimitive?.contentOrNull
                    return TokenResult.TwoFactorRequired(providers, msg)
                }
                val errMsg = parsed?.get("error_description")?.jsonPrimitive?.contentOrNull
                    ?: parsed?.get("ErrorModel")?.let {
                        runCatching { it.jsonObject["Message"]?.jsonPrimitive?.contentOrNull }.getOrNull()
                    }
                    ?: parsed?.get("error")?.jsonPrimitive?.contentOrNull
                    ?: "HTTP ${resp.code}: ${body.take(200)}"
                TokenResult.Error(errMsg)
            }
        } catch (e: Exception) {
            TokenResult.Error(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun Request.Builder.applyBitwardenHeaders(clientId: String = WearPaths.DEFAULT_SSO_CLIENT_ID): Request.Builder = this
        .header("Accept", "application/json")
        .header("Bitwarden-Client-Name", clientId)
        .header("Bitwarden-Client-Version", "2025.1.0")
        .header("Device-Type", "0")
        .header("User-Agent", "Bitwarden_$clientId/2025.1.0 (Android; WearOS-TOTP)")

    private fun base64Url(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    companion object {
        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build()
    }
}
