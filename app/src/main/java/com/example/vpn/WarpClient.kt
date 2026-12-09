package com.example.vpn

import com.example.data.model.WarpAccountState
import com.wireguard.crypto.KeyPair
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

data class EndpointProbeResult(
    val endpoint: String,
    val latencyMs: Int
)

class WarpClient(
    private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()
) {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val apiBase = "https://api.cloudflareclient.com/v0a2158"

    val candidateEndpoints = listOf(
        "162.159.192.1:2408",
        "162.159.192.8:500",
        "162.159.192.15:4500",
        "162.159.193.10:2408",
        "162.159.193.5:854",
        "162.159.195.2:894",
        "188.114.96.1:2408",
        "188.114.97.4:500",
        "188.114.98.12:4500",
        "188.114.99.7:1701"
    )

    val alternatePorts = listOf(2408, 500, 4500, 1701, 854, 894, 908, 939)

    suspend fun registerFreeWarp(existingLicenseKey: String = ""): Result<WarpAccountState> =
        withContext(Dispatchers.IO) {
            runCatching {
                val keyPair = KeyPair()
                val privBase64 = keyPair.privateKey.toBase64()
                val pubBase64 = keyPair.publicKey.toBase64()

                val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
                val payload = JSONObject()
                    .put("key", pubBase64)
                    .put("install_id", "")
                    .put("fcm_token", "")
                    .put("tos", sdf.format(Date()))
                    .put("type", "Android")
                    .put("model", "Android")
                    .put("locale", "en_US")
                    .toString()

                val regReq = Request.Builder()
                    .url("$apiBase/reg")
                    .post(payload.toRequestBody(jsonMedia))
                    .header("CF-Client-Version", "a-6.21-2158")
                    .header("User-Agent", "okhttp/3.12.1")
                    .build()

                val regBody = okHttpClient.newCall(regReq).execute().use { resp ->
                    val text = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("WARP registration failed (HTTP ${resp.code})")
                    }
                    text
                }

                val root = JSONObject(regBody)
                val deviceId = root.optString("id")
                val token = root.optString("token")
                val configObj = root.optJSONObject("config") ?: JSONObject()
                val clientId = configObj.optString("client_id", "")
                val ifaceObj = configObj.optJSONObject("interface")?.optJSONObject("addresses")
                val addrV4 = ifaceObj?.optString("v4", "172.16.0.2")?.let { "$it/32" } ?: "172.16.0.2/32"
                val addrV6 = ifaceObj?.optString("v6", "2606:4700:110::2")?.let { "$it/128" } ?: "2606:4700:110::2/128"
                val peerObj = configObj.optJSONArray("peers")?.optJSONObject(0)
                val peerPub = peerObj?.optString("public_key")
                    ?: "bmXOC+F1FxEMF9dyiK2H5/1SUtzH0JuVo51h2wPfgyo="
                val endpoint = peerObj?.optJSONObject("endpoint")?.optString("v4")
                    ?: "162.159.192.1:2408"

                // Enable WARP tunnel
                val patchReq = Request.Builder()
                    .url("$apiBase/reg/$deviceId")
                    .patch(JSONObject().put("warp_enabled", true).toString().toRequestBody(jsonMedia))
                    .header("Authorization", "Bearer $token")
                    .header("CF-Client-Version", "a-6.21-2158")
                    .build()
                okHttpClient.newCall(patchReq).execute().close()

                var state = WarpAccountState(
                    deviceId = deviceId,
                    accessToken = token,
                    licenseKey = existingLicenseKey.trim(),
                    privateKey = privBase64,
                    publicKey = pubBase64,
                    peerPublicKey = peerPub,
                    addressV4 = addrV4,
                    addressV6 = addrV6,
                    endpoint = endpoint,
                    clientIdBase64 = clientId,
                    isPlusActive = false
                )

                if (existingLicenseKey.isNotBlank()) {
                    state = bindLicenseKey(state, existingLicenseKey.trim()).getOrDefault(state)
                }
                state
            }
        }

    suspend fun bindLicenseKey(
        current: WarpAccountState,
        licenseKey: String
    ): Result<WarpAccountState> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanKey = licenseKey.trim()
            if (cleanKey.isBlank()) throw IllegalArgumentException("Empty license key")
            if (current.deviceId.isBlank() || current.accessToken.isBlank()) {
                return@runCatching registerFreeWarp(cleanKey).getOrThrow()
            }
            val putReq = Request.Builder()
                .url("$apiBase/reg/${current.deviceId}/account")
                .put(JSONObject().put("license", cleanKey).toString().toRequestBody(jsonMedia))
                .header("Authorization", "Bearer ${current.accessToken}")
                .header("CF-Client-Version", "a-6.21-2158")
                .build()
            okHttpClient.newCall(putReq).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("License key rejected (HTTP ${resp.code})")
                }
            }
            current.copy(licenseKey = cleanKey, isPlusActive = true)
        }
    }

    suspend fun scanCleanEndpoints(): List<EndpointProbeResult> = coroutineScope {
        candidateEndpoints.map { endpoint ->
            async(Dispatchers.IO) {
                val host = endpoint.substringBefore(":")
                val start = System.currentTimeMillis()
                val ok = runCatching {
                    Socket().use { sock ->
                        // Probe Cloudflare anycast HTTPS/443 reachability to rank lowest-latency edge IP
                        sock.connect(InetSocketAddress(host, 443), 1500)
                    }
                    true
                }.getOrDefault(false)
                if (ok) {
                    EndpointProbeResult(endpoint, (System.currentTimeMillis() - start).toInt().coerceAtLeast(1))
                } else {
                    null
                }
            }
        }.awaitAll().filterNotNull().sortedBy { it.latencyMs }
    }
}
