package dev.vwtotp.mobile

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import dev.vwtotp.core.BitwardenCrypto
import dev.vwtotp.core.PairingAck
import dev.vwtotp.core.PairingPayload
import dev.vwtotp.core.SsoAuthRequest
import dev.vwtotp.core.TokenResult
import dev.vwtotp.core.TokenSuccess
import dev.vwtotp.core.VaultwardenClient
import dev.vwtotp.core.WearPaths
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

sealed interface PairingStep {
    data object ServerInput : PairingStep
    data object WaitingForBrowser : PairingStep
    data class TwoFactorInput(val providers: List<Int>) : PairingStep
    data class MasterPasswordInput(val kdf: Int, val iterations: Int) : PairingStep
    data class SendingToWatch(val foundTotpCount: Int) : PairingStep
    data class Completed(val syncedCount: Int) : PairingStep
}

data class PairingUiState(
    val step: PairingStep = PairingStep.ServerInput,
    val serverUrl: String = "",
    val email: String = "",
    val twoFactorCode: String = "",
    val masterPassword: String = "",
    val connectedWatchNames: List<String> = emptyList(),
    val isBusy: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
)

class PairingViewModel(application: Application) : AndroidViewModel(application), MessageClient.OnMessageReceivedListener {
    private val client = VaultwardenClient()
    private val json = Json { ignoreUnknownKeys = true }
    private val prefs = application.getSharedPreferences("vw_pairing_tmp", Application.MODE_PRIVATE)
    private val messageClient = Wearable.getMessageClient(application)
    private val nodeClient = Wearable.getNodeClient(application)

    private val _uiState = MutableStateFlow(
        PairingUiState(
            serverUrl = prefs.getString("serverUrl", "").orEmpty(),
            email = prefs.getString("email", "").orEmpty(),
        ),
    )
    val uiState: StateFlow<PairingUiState> = _uiState.asStateFlow()

    private val loopbackServer = LoopbackCallbackServer()
    private var loopbackJob: Job? = null
    private var pendingSso: SsoAuthRequest? = restorePendingSso()
    private var pendingAuthCode: String? = null
    private var deviceIdentifier: String = prefs.getString("deviceId", null)
        ?: UUID.randomUUID().toString().also { prefs.edit().putString("deviceId", it).apply() }
    private var tokenSuccess: TokenSuccess? = null
    private var lastPairingPayload: PairingPayload? = null
    private var pendingAck: CompletableDeferred<PairingAck>? = null

    init {
        messageClient.addListener(this)
        refreshConnectedWatches()
    }

    override fun onCleared() {
        loopbackJob?.cancel()
        loopbackServer.stop()
        messageClient.removeListener(this)
        super.onCleared()
    }

    override fun onMessageReceived(event: MessageEvent) {
        if (event.path == WearPaths.PAIRING_ACK) {
            val ack = runCatching {
                json.decodeFromString<PairingAck>(event.data.toString(Charsets.UTF_8))
            }.getOrElse { PairingAck(success = false, errorMessage = it.message) }
            pendingAck?.complete(ack)
        }
    }

    fun updateServerUrl(v: String) = _uiState.update { it.copy(serverUrl = v, errorMessage = null) }
    fun updateEmail(v: String) = _uiState.update { it.copy(email = v, errorMessage = null) }
    fun updateTwoFactorCode(v: String) = _uiState.update { it.copy(twoFactorCode = v.filter(Char::isDigit).take(8), errorMessage = null) }
    fun updateMasterPassword(v: String) = _uiState.update { it.copy(masterPassword = v, errorMessage = null) }

    fun refreshConnectedWatches() {
        viewModelScope.launch {
            val names = runCatching {
                nodeClient.connectedNodes.await().map { it.displayName }
            }.getOrDefault(emptyList())
            _uiState.update { it.copy(connectedWatchNames = names) }
        }
    }

    fun startSsoLogin(onReady: (String) -> Unit) {
        val state = _uiState.value
        val url = state.serverUrl.trim()
        val email = state.email.trim()
        if (url.isBlank() || email.isBlank()) {
            _uiState.update { it.copy(errorMessage = "请先填写 Vaultwarden 服务器地址和邮箱") }
            return
        }
        loopbackJob?.cancel()
        try {
            val redirectUri = loopbackServer.start()
            val req = client.buildDirectAuthorizeRequest(url, redirectUri = redirectUri)
            pendingSso = req
            savePendingSso(url, email, req)
            _uiState.update {
                it.copy(
                    isBusy = false,
                    step = PairingStep.WaitingForBrowser,
                    errorMessage = null,
                    statusMessage = "请在浏览器完成 Authentik 登录，授权后将自动返回本 App",
                )
            }
            loopbackJob = viewModelScope.launch {
                val cb = loopbackServer.awaitCallback() ?: return@launch
                handleLoopbackCallback(cb)
            }
            onReady(req.authorizeUrl)
        } catch (e: Exception) {
            loopbackServer.stop()
            _uiState.update {
                it.copy(
                    isBusy = false,
                    errorMessage = "发起 SSO 失败：${e.message}",
                )
            }
        }
    }

    private fun handleLoopbackCallback(cb: LoopbackResult) {
        if (!cb.error.isNullOrBlank()) {
            _uiState.update { it.copy(step = PairingStep.ServerInput, errorMessage = "Authentik 登录失败：${cb.error}") }
            return
        }
        val req = pendingSso ?: restorePendingSso()
        if (req == null || cb.code.isNullOrBlank()) {
            _uiState.update { it.copy(step = PairingStep.ServerInput, errorMessage = "未获取到授权码，请重新发起登录") }
            return
        }
        if (cb.state != req.state) {
            _uiState.update { it.copy(step = PairingStep.ServerInput, errorMessage = "SSO state 校验不匹配，请重试") }
            return
        }
        pendingSso = req
        pendingAuthCode = cb.code
        exchangeCode(code = cb.code, twoFactorCode = null, twoFactorProvider = 0)
    }

    fun submitTwoFactor() {
        val code = pendingAuthCode
        val totp = _uiState.value.twoFactorCode.trim()
        if (code.isNullOrBlank()) {
            _uiState.update { it.copy(step = PairingStep.ServerInput, errorMessage = "SSO 授权已过期，请重新登录") }
            return
        }
        if (totp.length < 6) {
            _uiState.update { it.copy(errorMessage = "请输入完整的 6 位验证码") }
            return
        }
        val providers = (_uiState.value.step as? PairingStep.TwoFactorInput)?.providers.orEmpty()
        val provider = if (0 in providers) 0 else (providers.firstOrNull() ?: 0)
        exchangeCode(code = code, twoFactorCode = totp, twoFactorProvider = provider)
    }

    private fun exchangeCode(code: String, twoFactorCode: String?, twoFactorProvider: Int) {
        val req = pendingSso ?: return
        val serverUrl = _uiState.value.serverUrl.trim()
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true, errorMessage = null, statusMessage = "正在与 Vaultwarden 验证登录...") }
            when (
                val res = client.exchangeSsoCode(
                    serverUrl = serverUrl,
                    code = code,
                    codeVerifier = req.codeVerifier,
                    redirectUri = req.redirectUri,
                    deviceIdentifier = deviceIdentifier,
                    clientId = req.clientId,
                    twoFactorToken = twoFactorCode,
                    twoFactorProvider = twoFactorProvider,
                )
            ) {
                is TokenResult.Success -> {
                    tokenSuccess = res.token
                    if (res.token.refreshToken.isNullOrBlank() || res.token.protectedKey.isNullOrBlank()) {
                        _uiState.update {
                            it.copy(
                                isBusy = false,
                                step = PairingStep.ServerInput,
                                errorMessage = "服务端未返回 refresh_token 或加密密钥（请检查 Vaultwarden SSO_SCOPES 是否包含 offline_access）",
                            )
                        }
                        return@launch
                    }
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            step = PairingStep.MasterPasswordInput(res.token.kdf, res.token.kdfIterations),
                            twoFactorCode = "",
                            statusMessage = "登录成功！请输入一次主密码用于本地解出密码库密钥（主密码不会保存或发给手表）",
                        )
                    }
                }
                is TokenResult.TwoFactorRequired -> {
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            step = PairingStep.TwoFactorInput(res.providers),
                            statusMessage = "需要 Vaultwarden 二步验证，请输入 6 位 TOTP 验证码",
                        )
                    }
                }
                is TokenResult.Error -> {
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            statusMessage = null,
                            errorMessage = "验证失败：${res.message}",
                        )
                    }
                }
            }
        }
    }

    fun unlockAndPairWatch() {
        val token = tokenSuccess ?: run {
            _uiState.update { it.copy(step = PairingStep.ServerInput, errorMessage = "登录态丢失，请重新登录") }
            return
        }
        val password = _uiState.value.masterPassword
        if (password.isEmpty()) {
            _uiState.update { it.copy(errorMessage = "请输入主密码") }
            return
        }
        val serverUrl = client.normalizeServerUrl(_uiState.value.serverUrl)
        val email = _uiState.value.email.trim()

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isBusy = true,
                    errorMessage = null,
                    statusMessage = "正在本地派生密钥并解密验证（Argon2id 可能需要 1~3 秒）...",
                )
            }
            val result = withContext(Dispatchers.Default) {
                runCatching {
                    val masterKey = BitwardenCrypto.deriveMasterKey(
                        password = password,
                        email = email,
                        kdf = token.kdf,
                        iterations = token.kdfIterations,
                        memoryMb = token.kdfMemory,
                        parallelism = token.kdfParallelism,
                    )
                    val stretched = BitwardenCrypto.stretchMasterKey(masterKey)
                    masterKey.fill(0)
                    val userKey = BitwardenCrypto.decryptUserKey(token.protectedKey!!, stretched)
                    stretched.wipe()
                    val accounts = client.syncTotpAccounts(serverUrl, token.accessToken, userKey)
                    val payload = PairingPayload(
                        serverUrl = serverUrl,
                        email = email,
                        refreshToken = token.refreshToken!!,
                        userKeyBase64 = userKey.toBase64(),
                        deviceIdentifier = deviceIdentifier,
                        clientId = pendingSso?.clientId ?: WearPaths.DEFAULT_SSO_CLIENT_ID,
                    )
                    userKey.wipe()
                    payload to accounts.size
                }
            }
            // Clear plaintext master password from UI state immediately regardless of outcome
            _uiState.update { it.copy(masterPassword = "") }

            result.fold(
                onSuccess = { (payload, count) ->
                    lastPairingPayload = payload
                    sendPayloadToWatch(payload, count)
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isBusy = false,
                            statusMessage = null,
                            errorMessage = "解密或校验失败（请确认主密码正确）：${err.message}",
                        )
                    }
                },
            )
        }
    }

    fun retrySendToWatch() {
        val payload = lastPairingPayload ?: return
        val count = (_uiState.value.step as? PairingStep.SendingToWatch)?.foundTotpCount ?: 0
        viewModelScope.launch { sendPayloadToWatch(payload, count) }
    }

    private suspend fun sendPayloadToWatch(payload: PairingPayload, foundCount: Int) {
        _uiState.update {
            it.copy(
                step = PairingStep.SendingToWatch(foundCount),
                isBusy = true,
                errorMessage = null,
                statusMessage = "验证通过（发现 $foundCount 个 TOTP）！正在通过蓝牙发送给手表...",
            )
        }
        val nodes = runCatching { nodeClient.connectedNodes.await() }.getOrDefault(emptyList())
        if (nodes.isEmpty()) {
            _uiState.update {
                it.copy(
                    isBusy = false,
                    connectedWatchNames = emptyList(),
                    errorMessage = "未检测到已连接的 Wear OS 手表。请确认手表已蓝牙连接手机并安装了手表端 App，然后点「重试发送」。",
                )
            }
            return
        }

        val ackDeferred = CompletableDeferred<PairingAck>()
        pendingAck = ackDeferred

        val bytes = json.encodeToString(payload).toByteArray(Charsets.UTF_8)
        var sentAny = false
        for (node in nodes) {
            runCatching {
                messageClient.sendMessage(node.id, WearPaths.PAIRING, bytes).await()
                sentAny = true
            }
        }
        if (!sentAny) {
            _uiState.update {
                it.copy(isBusy = false, errorMessage = "蓝牙发送失败，请确认手表屏幕亮起且已安装手表端 App")
            }
            return
        }

        val ack = withTimeoutOrNull(20_000L) { ackDeferred.await() }
        when {
            ack == null -> _uiState.update {
                it.copy(
                    isBusy = false,
                    errorMessage = "已发送到手表，但等待手表确认超时。请打开手表上的「VW TOTP」App 查看是否已同步，或点「重试发送」。",
                )
            }
            ack.success -> {
                clearTemporaryState()
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        step = PairingStep.Completed(ack.syncedCount),
                        statusMessage = null,
                        errorMessage = null,
                    )
                }
            }
            else -> _uiState.update {
                it.copy(
                    isBusy = false,
                    errorMessage = "手表端保存或同步失败：${ack.errorMessage ?: "未知错误"}",
                )
            }
        }
    }

    fun resetToStart() {
        tokenSuccess = null
        pendingAuthCode = null
        lastPairingPayload = null
        _uiState.update {
            it.copy(
                step = PairingStep.ServerInput,
                twoFactorCode = "",
                masterPassword = "",
                isBusy = false,
                statusMessage = null,
                errorMessage = null,
            )
        }
    }

    private fun savePendingSso(serverUrl: String, email: String, req: SsoAuthRequest) {
        prefs.edit()
            .putString("serverUrl", serverUrl)
            .putString("email", email)
            .putString("sso_state", req.state)
            .putString("sso_verifier", req.codeVerifier)
            .putString("sso_redirect", req.redirectUri)
            .putString("sso_url", req.authorizeUrl)
            .putString("sso_client_id", req.clientId)
            .apply()
    }

    private fun restorePendingSso(): SsoAuthRequest? {
        val state = prefs.getString("sso_state", null) ?: return null
        val verifier = prefs.getString("sso_verifier", null) ?: return null
        val redirect = prefs.getString("sso_redirect", null) ?: return null
        val url = prefs.getString("sso_url", null) ?: return null
        val clientId = prefs.getString("sso_client_id", WearPaths.DEFAULT_SSO_CLIENT_ID)
            ?: WearPaths.DEFAULT_SSO_CLIENT_ID
        return SsoAuthRequest(url, state, verifier, redirect, clientId)
    }

    private fun clearTemporaryState() {
        prefs.edit().clear().apply()
        tokenSuccess = null
        pendingAuthCode = null
        lastPairingPayload = null
        pendingSso = null
    }
}
