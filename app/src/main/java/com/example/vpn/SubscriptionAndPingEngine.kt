package com.example.vpn

import android.content.Context
import android.util.Base64
import com.example.data.local.ServerProfileEntity
import com.example.data.local.SubscriptionEntity
import com.example.data.model.DnsPreset
import com.example.data.model.VpnProtocol
import com.example.data.repository.VpnRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import libXray.LibXray
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

class SubscriptionAndPingEngine(
    private val context: Context,
    private val repository: VpnRepository,
    private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()
) {
    suspend fun syncSubscription(
        subscription: SubscriptionEntity,
        maxNodesPerFreeFeed: Int = 60
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder()
                .url(subscription.url)
                .header("User-Agent", "AegisNet/1.0 (Android)")
                .build()

            val body = okHttpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("HTTP ${resp.code} fetching ${subscription.title}")
                }
                resp.body?.string().orEmpty()
            }

            var parsed = ConfigParser.parseBulkInput(
                rawText = body,
                isFreeFeed = subscription.isBuiltInFreeFeed,
                subscriptionId = subscription.id
            )
            if (subscription.isBuiltInFreeFeed && parsed.size > maxNodesPerFreeFeed) {
                // Keep a responsive, curated slice of top entries so Android 6 devices stay snappy
                parsed = parsed.take(maxNodesPerFreeFeed)
            }
            repository.replaceSubscriptionServers(subscription, parsed)
            repository.log("INFO", "XRAY", "Synced ${parsed.size} nodes from ${subscription.title}")
            parsed.size
        }
    }

    suspend fun syncAllSubscriptions(): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val subs = repository.getAllSubscriptionsOnce().filter { it.autoSyncEnabled }
            var total = 0
            for (sub in subs) {
                syncSubscription(sub).onSuccess { total += it }
            }
            total
        }
    }

    suspend fun measureRealDelay(profile: ServerProfileEntity): Int? = withContext(Dispatchers.IO) {
        if (profile.protocol == VpnProtocol.XRAY) {
            // Try Xray core real-delay ping first; fall back to TCP/TLS handshake ping
            val coreDelay = runCatching { measureXrayCoreDelay(profile) }.getOrNull()
            if (coreDelay != null && coreDelay > 0) return@withContext coreDelay
        }
        measureTcpConnectLatency(profile.host, profile.port)
    }

    suspend fun testAllServersLatency(
        servers: List<ServerProfileEntity>,
        onProgress: (Long, Int?) -> Unit
    ) = coroutineScope {
        val semaphore = Semaphore(8)
        servers.map { server ->
            async(Dispatchers.IO) {
                semaphore.withPermit {
                    val latency = measureRealDelay(server)
                    repository.updateLatency(server.id, latency)
                    onProgress(server.id, latency)
                }
            }
        }.awaitAll()
    }

    private fun measureXrayCoreDelay(profile: ServerProfileEntity): Int? {
        val configJson = ConfigParser.buildXrayConfigJson(
            profile = profile,
            dnsPreset = DnsPreset.CLOUDFLARE,
            customDnsPrimary = "1.1.1.1",
            customDnsSecondary = "1.0.0.1",
            tunMode = false,
            localSocksPort = 10829
        )
        val tempFile = File(context.cacheDir, "ping_${profile.id}.json")
        return try {
            tempFile.writeText(configJson)
            val pingReqJson = JSONObject()
                .put("datDir", context.filesDir.absolutePath)
                .put("configPath", tempFile.absolutePath)
                .put("timeout", 4)
                .put("url", "https://www.gstatic.com/generate_204")
                .put("proxy", "socks5://127.0.0.1:10829")
                .toString()
            val reqBase64 = Base64.encodeToString(pingReqJson.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            val respBase64 = LibXray.ping(reqBase64)
            val respStr = String(Base64.decode(respBase64, Base64.DEFAULT), Charsets.UTF_8)
            val respObj = JSONObject(respStr)
            if (respObj.optBoolean("success", false)) {
                val ms = respObj.optInt("data", -1)
                if (ms > 0) ms else null
            } else {
                null
            }
        } finally {
            runCatching { tempFile.delete() }
        }
    }

    private fun measureTcpConnectLatency(host: String, port: Int): Int? {
        if (host.isBlank() || port <= 0) return null
        return runCatching {
            val start = System.currentTimeMillis()
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), 2800)
            }
            (System.currentTimeMillis() - start).toInt().coerceAtLeast(1)
        }.getOrNull()
    }
}
