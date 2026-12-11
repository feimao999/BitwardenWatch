package dev.vwtotp.core

import kotlinx.serialization.Serializable

object WearPaths {
    const val PAIRING = "/vw_totp/pairing"
    const val PAIRING_ACK = "/vw_totp/pairing_ack"
    const val DEFAULT_SSO_CLIENT_ID = "cli"
    const val APP_RETURN_URI = "vw-totp://sso-done"
}

@Serializable
data class TotpAccount(
    val id: String,
    val name: String,
    val username: String = "",
    val totpRaw: String,
    val favorite: Boolean = false,
    val iconUrl: String? = null,
)

@Serializable
data class PairingPayload(
    val serverUrl: String,
    val email: String,
    val refreshToken: String,
    val userKeyBase64: String,
    val deviceIdentifier: String,
    val deviceName: String = "WearOS-TOTP",
    val clientId: String = WearPaths.DEFAULT_SSO_CLIENT_ID,
)

@Serializable
data class PairingAck(
    val success: Boolean,
    val syncedCount: Int = 0,
    val errorMessage: String? = null,
)
