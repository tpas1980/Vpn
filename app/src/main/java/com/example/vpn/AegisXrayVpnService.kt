package com.example.vpn

import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.TrafficStats
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import androidx.core.app.ServiceCompat
import com.example.data.local.AegisDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import libXray.DialerController
import libXray.LibXray
import org.json.JSONObject

class AegisXrayVpnService : VpnService() {

    companion object {
        const val ACTION_START = "com.example.vpn.ACTION_START_XRAY"
        const val ACTION_STOP = "com.example.vpn.ACTION_STOP_XRAY"
        const val EXTRA_CONFIG_JSON = "extra_config_json"
        const val EXTRA_PROFILE_NAME = "extra_profile_name"
        const val EXTRA_DNS_PRIMARY = "extra_dns_primary"
        const val EXTRA_DNS_SECONDARY = "extra_dns_secondary"
        const val EXTRA_SPLIT_MODE = "extra_split_mode"
        const val EXTRA_SPLIT_PACKAGES = "extra_split_packages"
        const val EXTRA_MTU = "extra_mtu"

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running.asStateFlow()

        private val _rxBps = MutableStateFlow(0L)
        val rxBps: StateFlow<Long> = _rxBps.asStateFlow()

        private val _txBps = MutableStateFlow(0L)
        val txBps: StateFlow<Long> = _txBps.asStateFlow()

        private val _totalRx = MutableStateFlow(0L)
        val totalRx: StateFlow<Long> = _totalRx.asStateFlow()

        private val _totalTx = MutableStateFlow(0L)
        val totalTx: StateFlow<Long> = _totalTx.asStateFlow()

        private val _lastError = MutableStateFlow<String?>(null)
        val lastError: StateFlow<String?> = _lastError.asStateFlow()
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var tunInterface: ParcelFileDescriptor? = null
    private var statsJob: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopTunnel()
            return START_NOT_STICKY
        }

        val configJson = intent?.getStringExtra(EXTRA_CONFIG_JSON)
        if (configJson.isNullOrBlank()) {
            stopSelf()
            return START_NOT_STICKY
        }

        val profileName = intent.getStringExtra(EXTRA_PROFILE_NAME) ?: "AegisNet Xray"
        val dnsPrimary = intent.getStringExtra(EXTRA_DNS_PRIMARY) ?: "1.1.1.1"
        val dnsSecondary = intent.getStringExtra(EXTRA_DNS_SECONDARY) ?: "1.0.0.1"
        val splitMode = intent.getStringExtra(EXTRA_SPLIT_MODE) ?: "DISABLED"
        val splitPackages = intent.getStringArrayListExtra(EXTRA_SPLIT_PACKAGES) ?: arrayListOf()
        val mtu = intent.getIntExtra(EXTRA_MTU, 1500)

        promoteToForeground(profileName)

        serviceScope.launch {
            startXrayTunnel(
                configJson = configJson,
                dnsPrimary = dnsPrimary,
                dnsSecondary = dnsSecondary,
                splitMode = splitMode,
                splitPackages = splitPackages,
                mtu = mtu
            )
        }
        return START_STICKY
    }

    private fun promoteToForeground(profileName: String) {
        val stopPendingIntent = PendingIntent.getService(
            this,
            101,
            Intent(this, AegisXrayVpnService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompatHelper.buildTunnelNotification(
            context = this,
            title = "AegisNet • $profileName",
            subtitle = "Encrypted tunnel active",
            disconnectActionIntent = stopPendingIntent
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceCompat.startForeground(
                this,
                NotificationCompatHelper.NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NotificationCompatHelper.NOTIFICATION_ID, notification)
        }
    }

    private suspend fun startXrayTunnel(
        configJson: String,
        dnsPrimary: String,
        dnsSecondary: String,
        splitMode: String,
        splitPackages: List<String>,
        mtu: Int
    ) {
        try {
            _lastError.value = null
            if (LibXray.getXrayState()) {
                runCatching { LibXray.stopXray() }
            }
            tunInterface?.close()

            val builder = Builder()
                .setSession("AegisNet Xray")
                .setMtu(mtu)
                .addAddress("10.0.0.2", 30)
                .addRoute("0.0.0.0", 0)
                .addDnsServer(dnsPrimary)

            if (dnsSecondary.isNotBlank() && dnsSecondary != dnsPrimary) {
                runCatching { builder.addDnsServer(dnsSecondary) }
            }

            when (splitMode) {
                "BYPASS_SELECTED" -> {
                    for (pkg in splitPackages) {
                        runCatching { builder.addDisallowedApplication(pkg) }
                    }
                    runCatching { builder.addDisallowedApplication(packageName) }
                }
                "ONLY_SELECTED" -> {
                    for (pkg in splitPackages) {
                        if (pkg != packageName) {
                            runCatching { builder.addAllowedApplication(pkg) }
                        }
                    }
                }
                else -> {
                    runCatching { builder.addDisallowedApplication(packageName) }
                }
            }

            val pfd = builder.establish()
                ?: throw IllegalStateException("VpnService.Builder.establish() returned null")
            tunInterface = pfd

            LibXray.registerDialerController(object : DialerController {
                override fun protectFd(fd: Long): Boolean = protect(fd.toInt())
            })
            LibXray.setTunFd(pfd.fd)

            val requestBase64 = LibXray.newXrayRunFromJSONRequest(filesDir.absolutePath, configJson)
            val responseBase64 = LibXray.runXrayFromJSON(requestBase64)
            val responseJson = decodeResponse(responseBase64)
            if (responseJson != null && !responseJson.optBoolean("success", true)) {
                val err = responseJson.optString("error", "Xray core start error")
                throw IllegalStateException(err)
            }

            _running.value = true
            startTrafficMonitor()
            AegisDatabase.getInstance(this).connectionLogDao().insert(
                com.example.data.local.ConnectionLogEntity(
                    level = "INFO",
                    protocol = "XRAY",
                    message = "Xray tunnel started (MTU $mtu, fd=${pfd.fd})"
                )
            )
        } catch (e: Exception) {
            _lastError.value = e.message ?: "Xray failed to start"
            _running.value = false
            runCatching {
                AegisDatabase.getInstance(this).connectionLogDao().insert(
                    com.example.data.local.ConnectionLogEntity(
                        level = "ERROR",
                        protocol = "XRAY",
                        message = e.message ?: "Unknown Xray error"
                    )
                )
            }
            stopTunnel()
        }
    }

    private fun startTrafficMonitor() {
        statsJob?.cancel()
        statsJob = serviceScope.launch {
            val uid = Process.myUid()
            var prevRx = TrafficStats.getUidRxBytes(uid).coerceAtLeast(0L)
            var prevTx = TrafficStats.getUidTxBytes(uid).coerceAtLeast(0L)
            val baseRx = prevRx
            val baseTx = prevTx

            while (isActive && _running.value) {
                delay(1000L)
                val curRx = TrafficStats.getUidRxBytes(uid).coerceAtLeast(0L)
                val curTx = TrafficStats.getUidTxBytes(uid).coerceAtLeast(0L)
                _rxBps.value = (curRx - prevRx).coerceAtLeast(0L)
                _txBps.value = (curTx - prevTx).coerceAtLeast(0L)
                _totalRx.value = (curRx - baseRx).coerceAtLeast(0L)
                _totalTx.value = (curTx - baseTx).coerceAtLeast(0L)
                prevRx = curRx
                prevTx = curTx
            }
        }
    }

    private fun stopTunnel() {
        statsJob?.cancel()
        _running.value = false
        _rxBps.value = 0L
        _txBps.value = 0L
        serviceScope.launch {
            runCatching {
                if (LibXray.getXrayState()) {
                    LibXray.stopXray()
                }
            }
            runCatching { tunInterface?.close() }
            tunInterface = null
            stopForegroundCompat()
            stopSelf()
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    override fun onRevoke() {
        stopTunnel()
        super.onRevoke()
    }

    override fun onDestroy() {
        statsJob?.cancel()
        runCatching {
            if (LibXray.getXrayState()) LibXray.stopXray()
        }
        runCatching { tunInterface?.close() }
        tunInterface = null
        _running.value = false
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun decodeResponse(base64: String?): JSONObject? {
        if (base64.isNullOrBlank()) return null
        return runCatching {
            val jsonStr = String(android.util.Base64.decode(base64, android.util.Base64.DEFAULT), Charsets.UTF_8)
            JSONObject(jsonStr)
        }.getOrNull()
    }
}
