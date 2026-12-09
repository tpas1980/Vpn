package com.example.data.model

import com.example.data.local.ServerProfileEntity

sealed interface ConnectionUiState {
    data object Disconnected : ConnectionUiState

    data class Connecting(
        val profile: ServerProfileEntity,
        val stageLabelEn: String,
        val stageLabelFa: String,
        val activeTier: BypassTier = BypassTier.DIRECT
    ) : ConnectionUiState

    data class BypassProbing(
        val profile: ServerProfileEntity,
        val attemptedTier: BypassTier,
        val nextTier: BypassTier,
        val detailEn: String,
        val detailFa: String
    ) : ConnectionUiState

    data class Connected(
        val profile: ServerProfileEntity,
        val activeTier: BypassTier,
        val transportSummaryEn: String,
        val transportSummaryFa: String,
        val connectedSinceMs: Long,
        val uploadBytesPerSec: Long = 0L,
        val downloadBytesPerSec: Long = 0L,
        val totalRxBytes: Long = 0L,
        val totalTxBytes: Long = 0L
    ) : ConnectionUiState

    data class Error(
        val messageEn: String,
        val messageFa: String,
        val profile: ServerProfileEntity? = null
    ) : ConnectionUiState
}

data class WarpAccountState(
    val deviceId: String = "",
    val accessToken: String = "",
    val licenseKey: String = "",
    val privateKey: String = "",
    val publicKey: String = "",
    val peerPublicKey: String = "bmXOC+F1FxEMF9dyiK2H5/1SUtzH0JuVo51h2wPfgyo=",
    val addressV4: String = "172.16.0.2/32",
    val addressV6: String = "2606:4700:110:8a36:df92:102a:9602:fa18/128",
    val endpoint: String = "162.159.192.1:2408",
    val clientIdBase64: String = "",
    val isPlusActive: Boolean = false
) {
    val isRegistered: Boolean
        get() = privateKey.isNotBlank() && endpoint.isNotBlank()
}

data class InstalledAppInfo(
    val packageName: String,
    val appName: String
)
