package com.example.vpn

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import com.example.data.local.PreferencesRepository
import com.example.data.local.ServerProfileEntity
import com.example.data.local.UserSettings
import com.example.data.model.BypassTier
import com.example.data.model.ConnectionUiState
import com.example.data.model.InstalledAppInfo
import com.example.data.model.VpnProtocol
import com.example.data.repository.VpnRepository
import com.tim.basevpn.state.ConnectionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class VpnOrchestrator(
    private val context: Context,
    private val repository: VpnRepository,
    private val preferencesRepository: PreferencesRepository,
    private val subscriptionAndPingEngine: SubscriptionAndPingEngine,
    val warpClient: WarpClient
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val wireGuardManager = WireGuardManager(context)
    private val openVpnManager = OpenVpnManager(context)

    private val _connectionState = MutableStateFlow<ConnectionUiState>(ConnectionUiState.Disconnected)
    val connectionState: StateFlow<ConnectionUiState> = _connectionState.asStateFlow()

    private var telemetryJob: Job? = null
    private var activeConnectJob: Job? = null
    private var userRequestedDisconnect = false

    fun prepareVpnPermissionIntent(): Intent? {
        return VpnService.prepare(context) ?: wireGuardManager.prepareVpnIntent()
    }

    fun connect(profile: ServerProfileEntity) {
        activeConnectJob?.cancel()
        userRequestedDisconnect = false
        activeConnectJob = scope.launch {
            val settings = preferencesRepository.settingsFlow.first()
            stopAllCoresInternal()
            repository.markConnected(profile.id)

            when (profile.protocol) {
                VpnProtocol.XRAY -> connectXray(profile, settings, BypassTier.DIRECT)
                VpnProtocol.OPENVPN -> connectOpenVpn(profile, BypassTier.DIRECT)
                VpnProtocol.WIREGUARD, VpnProtocol.WARP -> connectWireGuardWithCascade(profile, settings)
            }
        }
    }

    fun disconnect() {
        userRequestedDisconnect = true
        activeConnectJob?.cancel()
        telemetryJob?.cancel()
        scope.launch {
            stopAllCoresInternal()
            _connectionState.value = ConnectionUiState.Disconnected
            repository.log("INFO", "VPN", "Disconnected by user")
        }
    }

    private suspend fun stopAllCoresInternal() {
        telemetryJob?.cancel()
        if (AegisXrayVpnService.running.value) {
            val stopIntent = Intent(context, AegisXrayVpnService::class.java).apply {
                action = AegisXrayVpnService.ACTION_STOP
            }
            runCatching { context.startService(stopIntent) }
            delay(300L)
        }
        wireGuardManager.stopTunnel()
        openVpnManager.stopOpenVpn()
    }

    private suspend fun connectXray(
        profile: ServerProfileEntity,
        settings: UserSettings,
        tier: BypassTier,
        xrayJsonOverride: String? = null,
        summaryEn: String = profile.transportLabel.ifBlank { "Xray Encrypted" },
        summaryFa: String = "تونل رمزنگاری‌شده Xray"
    ) {
        _connectionState.value = ConnectionUiState.Connecting(
            profile = profile,
            stageLabelEn = "Starting Xray core...",
            stageLabelFa = "در حال راه‌اندازی هسته Xray...",
            activeTier = tier
        )

        val configJson = xrayJsonOverride ?: runCatching {
            ConfigParser.buildXrayConfigJson(
                profile = profile,
                dnsPreset = settings.dnsPreset,
                customDnsPrimary = settings.customDnsPrimary,
                customDnsSecondary = settings.customDnsSecondary,
                tunMode = true
            )
        }.getOrElse { err ->
            _connectionState.value = ConnectionUiState.Error(
                messageEn = err.message ?: "Invalid Xray configuration",
                messageFa = "پیکربندی Xray معتبر نیست",
                profile = profile
            )
            return
        }

        val dnsPrimary = if (settings.dnsPreset.name == "CUSTOM") settings.customDnsPrimary else settings.dnsPreset.primary
        val dnsSecondary = if (settings.dnsPreset.name == "CUSTOM") settings.customDnsSecondary else settings.dnsPreset.secondary

        val intent = Intent(context, AegisXrayVpnService::class.java).apply {
            action = AegisXrayVpnService.ACTION_START
            putExtra(AegisXrayVpnService.EXTRA_CONFIG_JSON, configJson)
            putExtra(AegisXrayVpnService.EXTRA_PROFILE_NAME, profile.name)
            putExtra(AegisXrayVpnService.EXTRA_DNS_PRIMARY, dnsPrimary)
            putExtra(AegisXrayVpnService.EXTRA_DNS_SECONDARY, dnsSecondary)
            putExtra(AegisXrayVpnService.EXTRA_SPLIT_MODE, settings.splitTunnelMode.name)
            putStringArrayListExtra(
                AegisXrayVpnService.EXTRA_SPLIT_PACKAGES,
                ArrayList(settings.splitTunnelPackages)
            )
            putExtra(AegisXrayVpnService.EXTRA_MTU, if (tier == BypassTier.WG_OVER_XRAY) 1280 else 1500)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent)
        } else {
            context.startService(intent)
        }

        val started = withTimeoutOrNull(8000L) {
            AegisXrayVpnService.running.first { it }
        } ?: false

        if (started) {
            val since = System.currentTimeMillis()
            _connectionState.value = ConnectionUiState.Connected(
                profile = profile,
                activeTier = tier,
                transportSummaryEn = summaryEn,
                transportSummaryFa = summaryFa,
                connectedSinceMs = since
            )
            observeXrayTelemetry(profile, tier, summaryEn, summaryFa, since, settings)
        } else {
            val err = AegisXrayVpnService.lastError.value ?: "Xray tunnel timeout"
            _connectionState.value = ConnectionUiState.Error(
                messageEn = err,
                messageFa = "خطا در برقراری تونل Xray: $err",
                profile = profile
            )
        }
    }

    private suspend fun connectOpenVpn(profile: ServerProfileEntity, tier: BypassTier) {
        _connectionState.value = ConnectionUiState.Connecting(
            profile = profile,
            stageLabelEn = "Connecting OpenVPN...",
            stageLabelFa = "در حال اتصال OpenVPN...",
            activeTier = tier
        )
        val sdkConfig = ConfigParser.toOpenVpnSdkConfig(profile)
        val res = openVpnManager.startOpenVpn(sdkConfig)
        if (res.isSuccess) {
            val since = System.currentTimeMillis()
            val summaryEn = if (tier == BypassTier.PROTOCOL_FALLBACK) "OpenVPN Fallback" else profile.transportLabel
            val summaryFa = if (tier == BypassTier.PROTOCOL_FALLBACK) "جایگزین خودکار OpenVPN" else "تونل OpenVPN"
            _connectionState.value = ConnectionUiState.Connected(
                profile = profile,
                activeTier = tier,
                transportSummaryEn = summaryEn,
                transportSummaryFa = summaryFa,
                connectedSinceMs = since
            )
            observeOpenVpnTelemetry(profile, tier, summaryEn, summaryFa, since)
            repository.log("INFO", "OPENVPN", "Connected to ${profile.name}")
        } else {
            val msg = res.exceptionOrNull()?.message ?: "OpenVPN failed"
            repository.log("ERROR", "OPENVPN", msg)
            _connectionState.value = ConnectionUiState.Error(
                messageEn = msg,
                messageFa = "اتصال OpenVPN برقرار نشد",
                profile = profile
            )
        }
    }

    private suspend fun connectWireGuardWithCascade(
        profile: ServerProfileEntity,
        settings: UserSettings
    ) {
        val baseConf = if (profile.protocol == VpnProtocol.WARP) {
            if (!settings.warpAccount.isRegistered) {
                _connectionState.value = ConnectionUiState.Connecting(
                    profile = profile,
                    stageLabelEn = "Registering Cloudflare WARP...",
                    stageLabelFa = "در حال ثبت‌نام و دریافت کلید کلودفلر WARP...",
                    activeTier = BypassTier.DIRECT
                )
                val reg = warpClient.registerFreeWarp(settings.warpAccount.licenseKey)
                val registered = reg.getOrElse {
                    _connectionState.value = ConnectionUiState.Error(
                        messageEn = it.message ?: "WARP registration failed",
                        messageFa = "ثبت اکانت کلودفلر WARP ناموفق بود",
                        profile = profile
                    )
                    return
                }
                preferencesRepository.saveWarpAccount(registered)
                ConfigParser.buildWarpWireGuardConf(registered)
            } else {
                ConfigParser.buildWarpWireGuardConf(settings.warpAccount)
            }
        } else {
            profile.rawConfig
        }

        val dnsPrimary = if (settings.dnsPreset.name == "CUSTOM") settings.customDnsPrimary else settings.dnsPreset.primary
        val dnsSecondary = if (settings.dnsPreset.name == "CUSTOM") settings.customDnsSecondary else settings.dnsPreset.secondary

        // TIER 0: Direct WireGuard
        _connectionState.value = ConnectionUiState.Connecting(
            profile = profile,
            stageLabelEn = "Handshaking WireGuard...",
            stageLabelFa = "در حال برقراری دست‌تکان وایرگارد...",
            activeTier = BypassTier.DIRECT
        )
        val tier0 = wireGuardManager.startTunnel(
            rawConfText = baseConf,
            endpointOverride = null,
            dnsPrimary = dnsPrimary,
            dnsSecondary = dnsSecondary,
            splitMode = settings.splitTunnelMode.name,
            splitPackages = settings.splitTunnelPackages,
            obfuscatePreHandshake = false
        )
        if (tier0.isSuccess) {
            markWireGuardConnected(
                profile = profile,
                tier = BypassTier.DIRECT,
                summaryEn = if (profile.protocol == VpnProtocol.WARP) "Cloudflare WARP Direct" else "WireGuard Direct",
                summaryFa = if (profile.protocol == VpnProtocol.WARP) "اتصال مستقیم کلودفلر WARP" else "وایرگارد مستقیم",
                settings = settings
            )
            return
        }
        repository.log("WARN", "WG_BYPASS", "Direct WireGuard blocked/timed out: ${tier0.exceptionOrNull()?.message}")

        if (!settings.smartWireGuardBypassEnabled) {
            _connectionState.value = ConnectionUiState.Error(
                messageEn = "WireGuard blocked by network",
                messageFa = "وایرگارد توسط شبکه مسدود شده است (حالت دور زدن هوشمند خاموش است)",
                profile = profile
            )
            return
        }

        // TIER 1: Clean Endpoint & Port Hopping
        _connectionState.value = ConnectionUiState.BypassProbing(
            profile = profile,
            attemptedTier = BypassTier.DIRECT,
            nextTier = BypassTier.CLEAN_ENDPOINT_PORT_HOP,
            detailEn = "WireGuard blocked — scanning clean endpoints & ports...",
            detailFa = "وایرگارد مسدود است — جستجوی آی‌پی و پورت تمیز..."
        )
        val hopCandidates = if (profile.protocol == VpnProtocol.WARP) {
            warpClient.scanCleanEndpoints().take(3).map { it.endpoint }
        } else {
            warpClient.alternatePorts.take(3).map { port -> "${profile.host}:$port" }
        }

        for (candidate in hopCandidates) {
            val res = wireGuardManager.startTunnel(
                rawConfText = baseConf,
                endpointOverride = candidate,
                dnsPrimary = dnsPrimary,
                dnsSecondary = dnsSecondary,
                splitMode = settings.splitTunnelMode.name,
                splitPackages = settings.splitTunnelPackages,
                obfuscatePreHandshake = false,
                handshakeTimeoutMs = 4200L
            )
            if (res.isSuccess) {
                markWireGuardConnected(
                    profile = profile,
                    tier = BypassTier.CLEAN_ENDPOINT_PORT_HOP,
                    summaryEn = "Bypass: Clean Endpoint ($candidate)",
                    summaryFa = "عبور از فیلتر: پورت/آی‌پی تمیز ($candidate)",
                    settings = settings
                )
                return
            }
        }

        // TIER 2: Obfuscated Handshake + Decoy UDP Padding (AmneziaWG style)
        if (settings.wireGuardObfuscationEnabled) {
            _connectionState.value = ConnectionUiState.BypassProbing(
                profile = profile,
                attemptedTier = BypassTier.CLEAN_ENDPOINT_PORT_HOP,
                nextTier = BypassTier.OBFUSCATED_HANDSHAKE,
                detailEn = "Applying DPI packet obfuscation & MTU 1280...",
                detailFa = "اعمال مبهم‌سازی بسته‌ها و ضد فیلتر DPI..."
            )
            val obfEndpoint = hopCandidates.firstOrNull()
            val tier2 = wireGuardManager.startTunnel(
                rawConfText = baseConf,
                endpointOverride = obfEndpoint,
                dnsPrimary = dnsPrimary,
                dnsSecondary = dnsSecondary,
                splitMode = settings.splitTunnelMode.name,
                splitPackages = settings.splitTunnelPackages,
                obfuscatePreHandshake = true,
                handshakeTimeoutMs = 5000L
            )
            if (tier2.isSuccess) {
                markWireGuardConnected(
                    profile = profile,
                    tier = BypassTier.OBFUSCATED_HANDSHAKE,
                    summaryEn = "Obfuscated WireGuard (Anti-DPI)",
                    summaryFa = "وایرگارد مبهم‌شده ضد DPI",
                    settings = settings
                )
                return
            }
            repository.log("WARN", "WG_BYPASS", "Obfuscated handshake blocked; escalating to Xray relay")
        }

        // TIER 3: WireGuard / WARP over Xray Tunnel (dialerProxy)
        if (settings.wireGuardOverXrayEnabled) {
            _connectionState.value = ConnectionUiState.BypassProbing(
                profile = profile,
                attemptedTier = BypassTier.OBFUSCATED_HANDSHAKE,
                nextTier = BypassTier.WG_OVER_XRAY,
                detailEn = "UDP blocked — wrapping WireGuard inside Xray tunnel...",
                detailFa = "پروتکل UDP مسدود است — عبور وایرگارد از تونل Xray..."
            )
            var relayXray = repository.getFastestByProtocol(VpnProtocol.XRAY)
            if (relayXray == null) {
                subscriptionAndPingEngine.syncAllSubscriptions()
                relayXray = repository.getFastestByProtocol(VpnProtocol.XRAY)
            }
            if (relayXray != null) {
                val chainedJson = runCatching {
                    ConfigParser.buildWireGuardOverXrayJson(
                        wgConfText = baseConf,
                        xrayRelayProfile = relayXray,
                        dnsPreset = settings.dnsPreset,
                        customDnsPrimary = settings.customDnsPrimary,
                        customDnsSecondary = settings.customDnsSecondary
                    )
                }.getOrNull()

                if (chainedJson != null) {
                    connectXray(
                        profile = profile,
                        settings = settings,
                        tier = BypassTier.WG_OVER_XRAY,
                        xrayJsonOverride = chainedJson,
                        summaryEn = "WireGuard-over-Xray (${relayXray.name})",
                        summaryFa = "وایرگارد روی تونل Xray (${relayXray.name})"
                    )
                    if (_connectionState.value is ConnectionUiState.Connected) return
                }
            }
        }

        // TIER 4: Automatic Protocol Fallback (Fastest Xray or OpenVPN)
        _connectionState.value = ConnectionUiState.BypassProbing(
            profile = profile,
            attemptedTier = BypassTier.WG_OVER_XRAY,
            nextTier = BypassTier.PROTOCOL_FALLBACK,
            detailEn = "Switching to fastest unblocked Xray / OpenVPN node...",
            detailFa = "تغییر خودکار به سریع‌ترین سرور Xray یا OpenVPN..."
        )
        val fallbackXray = repository.getFastestByProtocol(VpnProtocol.XRAY)
        if (fallbackXray != null) {
            connectXray(
                profile = fallbackXray,
                settings = settings,
                tier = BypassTier.PROTOCOL_FALLBACK,
                summaryEn = "Auto-Fallback Xray (${fallbackXray.name})",
                summaryFa = "اتصال جایگزین Xray (${fallbackXray.name})"
            )
            return
        }

        val fallbackOvpn = repository.getFastestByProtocol(VpnProtocol.OPENVPN)
        if (fallbackOvpn != null) {
            connectOpenVpn(fallbackOvpn, BypassTier.PROTOCOL_FALLBACK)
            return
        }

        _connectionState.value = ConnectionUiState.Error(
            messageEn = "All WireGuard bypass methods failed. Sync free Xray nodes or add a subscription.",
            messageFa = "تمام روش‌های دور زدن وایرگارد ناموفق بود. سرورهای رایگان Xray را همگام‌سازی کنید.",
            profile = profile
        )
    }

    private fun markWireGuardConnected(
        profile: ServerProfileEntity,
        tier: BypassTier,
        summaryEn: String,
        summaryFa: String,
        settings: UserSettings
    ) {
        val since = System.currentTimeMillis()
        _connectionState.value = ConnectionUiState.Connected(
            profile = profile,
            activeTier = tier,
            transportSummaryEn = summaryEn,
            transportSummaryFa = summaryFa,
            connectedSinceMs = since
        )
        observeWireGuardTelemetry(profile, tier, summaryEn, summaryFa, since, settings)
    }

    private fun observeXrayTelemetry(
        profile: ServerProfileEntity,
        tier: BypassTier,
        summaryEn: String,
        summaryFa: String,
        since: Long,
        settings: UserSettings
    ) {
        telemetryJob?.cancel()
        telemetryJob = scope.launch {
            launch {
                AegisXrayVpnService.running.collectLatest { isRunning ->
                    if (!isRunning && !userRequestedDisconnect) {
                        if (settings.autoReconnectEnabled) {
                            delay(1500L)
                            connect(profile)
                        } else {
                            _connectionState.value = ConnectionUiState.Disconnected
                        }
                    }
                }
            }
            while (true) {
                delay(1000L)
                if (!AegisXrayVpnService.running.value) break
                _connectionState.value = ConnectionUiState.Connected(
                    profile = profile,
                    activeTier = tier,
                    transportSummaryEn = summaryEn,
                    transportSummaryFa = summaryFa,
                    connectedSinceMs = since,
                    uploadBytesPerSec = AegisXrayVpnService.txBps.value,
                    downloadBytesPerSec = AegisXrayVpnService.rxBps.value,
                    totalRxBytes = AegisXrayVpnService.totalRx.value,
                    totalTxBytes = AegisXrayVpnService.totalTx.value
                )
            }
        }
    }

    private fun observeWireGuardTelemetry(
        profile: ServerProfileEntity,
        tier: BypassTier,
        summaryEn: String,
        summaryFa: String,
        since: Long,
        settings: UserSettings
    ) {
        telemetryJob?.cancel()
        telemetryJob = scope.launch {
            while (true) {
                delay(1000L)
                if (!wireGuardManager.isUp.value) {
                    if (!userRequestedDisconnect && settings.autoReconnectEnabled) {
                        delay(1500L)
                        connect(profile)
                    }
                    break
                }
                _connectionState.value = ConnectionUiState.Connected(
                    profile = profile,
                    activeTier = tier,
                    transportSummaryEn = summaryEn,
                    transportSummaryFa = summaryFa,
                    connectedSinceMs = since,
                    uploadBytesPerSec = wireGuardManager.txBps.value,
                    downloadBytesPerSec = wireGuardManager.rxBps.value,
                    totalRxBytes = wireGuardManager.totalRx.value,
                    totalTxBytes = wireGuardManager.totalTx.value
                )
            }
        }
    }

    private fun observeOpenVpnTelemetry(
        profile: ServerProfileEntity,
        tier: BypassTier,
        summaryEn: String,
        summaryFa: String,
        since: Long
    ) {
        telemetryJob?.cancel()
        telemetryJob = scope.launch {
            while (true) {
                delay(1000L)
                if (openVpnManager.state.value != ConnectionState.CONNECTED) {
                    if (!userRequestedDisconnect) {
                        _connectionState.value = ConnectionUiState.Disconnected
                    }
                    break
                }
                _connectionState.value = ConnectionUiState.Connected(
                    profile = profile,
                    activeTier = tier,
                    transportSummaryEn = summaryEn,
                    transportSummaryFa = summaryFa,
                    connectedSinceMs = since,
                    uploadBytesPerSec = openVpnManager.txBps.value,
                    downloadBytesPerSec = openVpnManager.rxBps.value,
                    totalRxBytes = openVpnManager.totalRx.value,
                    totalTxBytes = openVpnManager.totalTx.value
                )
            }
        }
    }

    suspend fun loadLaunchableApps(): List<InstalledAppInfo> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }
        resolved
            .mapNotNull { info ->
                val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                if (pkg == context.packageName) return@mapNotNull null
                val label = info.loadLabel(pm)?.toString() ?: pkg
                InstalledAppInfo(packageName = pkg, appName = label)
            }
            .distinctBy { it.packageName }
            .sortedBy { it.appName.lowercase() }
    }
}
