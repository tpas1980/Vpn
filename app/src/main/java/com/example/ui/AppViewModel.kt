package com.example.ui

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.AegisDatabase
import com.example.data.local.ConnectionLogEntity
import com.example.data.local.PreferencesRepository
import com.example.data.local.ServerProfileEntity
import com.example.data.local.SubscriptionEntity
import com.example.data.local.UserSettings
import com.example.data.model.AppLanguage
import com.example.data.model.ConnectionUiState
import com.example.data.model.DnsPreset
import com.example.data.model.InstalledAppInfo
import com.example.data.model.SplitTunnelMode
import com.example.data.model.ThemeMode
import com.example.data.model.VpnProtocol
import com.example.data.repository.VpnRepository
import com.example.vpn.ConfigParser
import com.example.vpn.EndpointProbeResult
import com.example.vpn.SubscriptionAndPingEngine
import com.example.vpn.VpnOrchestrator
import com.example.vpn.WarpClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class AppViewModel(application: Application) : AndroidViewModel(application) {

    private val database = AegisDatabase.getInstance(application)
    private val repository = VpnRepository(
        serverDao = database.serverProfileDao(),
        subscriptionDao = database.subscriptionDao(),
        logDao = database.connectionLogDao()
    )
    private val preferences = PreferencesRepository(application)
    private val warpClient = WarpClient()
    private val subAndPingEngine = SubscriptionAndPingEngine(application, repository)
    private val orchestrator = VpnOrchestrator(
        context = application,
        repository = repository,
        preferencesRepository = preferences,
        subscriptionAndPingEngine = subAndPingEngine,
        warpClient = warpClient
    )

    val settings: StateFlow<UserSettings> = preferences.settingsFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, UserSettings())

    val servers: StateFlow<List<ServerProfileEntity>> = repository.servers
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val subscriptions: StateFlow<List<SubscriptionEntity>> = repository.subscriptions
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val logs: StateFlow<List<ConnectionLogEntity>> = repository.logs
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val connectionState: StateFlow<ConnectionUiState> = orchestrator.connectionState

    val selectedServer: StateFlow<ServerProfileEntity?> = combine(servers, settings) { list, prefs ->
        list.firstOrNull { it.id == prefs.selectedServerId } ?: list.firstOrNull()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _isSyncingSubscriptions = MutableStateFlow(false)
    val isSyncingSubscriptions: StateFlow<Boolean> = _isSyncingSubscriptions.asStateFlow()

    private val _isPingingAll = MutableStateFlow(false)
    val isPingingAll: StateFlow<Boolean> = _isPingingAll.asStateFlow()

    private val _isScanningWarp = MutableStateFlow(false)
    val isScanningWarp: StateFlow<Boolean> = _isScanningWarp.asStateFlow()

    private val _warpEndpoints = MutableStateFlow<List<EndpointProbeResult>>(emptyList())
    val warpEndpoints: StateFlow<List<EndpointProbeResult>> = _warpEndpoints.asStateFlow()

    private val _installedApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    val installedApps: StateFlow<List<InstalledAppInfo>> = _installedApps.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    init {
        viewModelScope.launch {
            repository.ensureDefaultsSeeded()
            val existing = repository.getAllServersOnce()
            if (existing.none { it.protocol == VpnProtocol.WARP }) {
                repository.addServer(
                    ServerProfileEntity(
                        name = "Cloudflare WARP+ (Auto-Bypass)",
                        protocol = VpnProtocol.WARP,
                        host = "162.159.192.1",
                        port = 2408,
                        rawConfig = "WARP_MANAGED",
                        transportLabel = "WARP • Anti-Block",
                        countryCode = "CF",
                        isFreeNode = true,
                        isFavorite = true
                    )
                )
            }
            if (settings.value.selectedServerId == null) {
                val first = repository.getAllServersOnce().firstOrNull()
                if (first != null) preferences.setSelectedServerId(first.id)
            }
        }
    }

    fun prepareVpnIntent(): Intent? = orchestrator.prepareVpnPermissionIntent()

    fun toggleConnection() {
        val current = connectionState.value
        if (current is ConnectionUiState.Connected ||
            current is ConnectionUiState.Connecting ||
            current is ConnectionUiState.BypassProbing
        ) {
            orchestrator.disconnect()
            return
        }
        val target = selectedServer.value
        if (target == null) {
            showMessage("No server selected. Sync free Xray or import a config.")
            return
        }
        orchestrator.connect(target)
    }

    fun connectToServer(server: ServerProfileEntity) {
        viewModelScope.launch {
            preferences.setSelectedServerId(server.id)
            orchestrator.connect(server)
        }
    }

    fun selectServerOnly(server: ServerProfileEntity) {
        viewModelScope.launch {
            preferences.setSelectedServerId(server.id)
        }
    }

    fun autoSelectFastestAndConnect() {
        viewModelScope.launch {
            val all = repository.getAllServersOnce()
            if (all.isEmpty()) {
                syncAllSubscriptions()
                return@launch
            }
            _isPingingAll.value = true
            subAndPingEngine.testAllServersLatency(all) { _, _ -> }
            _isPingingAll.value = false
            val fastest = repository.getAllServersOnce()
                .filter { it.latencyMs != null }
                .minByOrNull { it.latencyMs ?: Int.MAX_VALUE }
                ?: all.first()
            preferences.setSelectedServerId(fastest.id)
            orchestrator.connect(fastest)
        }
    }

    fun syncAllSubscriptions() {
        if (_isSyncingSubscriptions.value) return
        viewModelScope.launch {
            _isSyncingSubscriptions.value = true
            val result = subAndPingEngine.syncAllSubscriptions()
            _isSyncingSubscriptions.value = false
            result.onSuccess { count ->
                showMessage("Synced $count Xray servers")
                if (count > 0) testAllPings()
            }.onFailure { err ->
                showMessage(err.message ?: "Subscription sync failed")
            }
        }
    }

    fun syncSingleSubscription(sub: SubscriptionEntity) {
        viewModelScope.launch {
            _isSyncingSubscriptions.value = true
            val res = subAndPingEngine.syncSubscription(sub)
            _isSyncingSubscriptions.value = false
            res.onSuccess { count -> showMessage("Synced $count nodes from ${sub.title}") }
                .onFailure { err -> showMessage(err.message ?: "Sync failed") }
        }
    }

    fun addSubscription(title: String, url: String) {
        if (url.isBlank()) return
        viewModelScope.launch {
            val id = repository.addSubscription(title, url)
            val added = repository.getAllSubscriptionsOnce().firstOrNull { it.id == id }
            if (added != null) {
                syncSingleSubscription(added)
            }
        }
    }

    fun deleteSubscription(id: Long) {
        viewModelScope.launch {
            repository.deleteSubscription(id)
        }
    }

    fun testAllPings() {
        if (_isPingingAll.value) return
        viewModelScope.launch {
            _isPingingAll.value = true
            val currentList = repository.getAllServersOnce()
            subAndPingEngine.testAllServersLatency(currentList) { _, _ -> }
            _isPingingAll.value = false
            showMessage("Latency check completed")
        }
    }

    fun importRawConfig(rawText: String) {
        viewModelScope.launch {
            val parsed = ConfigParser.parseBulkInput(rawText)
            if (parsed.isEmpty()) {
                showMessage("Could not recognize Xray, WireGuard, or OpenVPN config")
                return@launch
            }
            var firstId: Long? = null
            for (srv in parsed) {
                val id = repository.addServer(srv)
                if (firstId == null) firstId = id
            }
            if (firstId != null) preferences.setSelectedServerId(firstId)
            showMessage("Imported ${parsed.size} profile(s)")
        }
    }

    fun toggleFavorite(server: ServerProfileEntity) {
        viewModelScope.launch {
            repository.toggleFavorite(server.id, server.isFavorite)
        }
    }

    fun deleteServer(server: ServerProfileEntity) {
        viewModelScope.launch {
            repository.deleteServer(server.id)
        }
    }

    fun registerWarpAccount(licenseKey: String = "") {
        viewModelScope.launch {
            _isScanningWarp.value = true
            val res = warpClient.registerFreeWarp(licenseKey)
            _isScanningWarp.value = false
            res.onSuccess { state ->
                preferences.saveWarpAccount(state)
                showMessage("Cloudflare WARP account registered")
            }.onFailure { err ->
                showMessage(err.message ?: "WARP registration failed")
            }
        }
    }

    fun bindWarpLicense(licenseKey: String) {
        viewModelScope.launch {
            _isScanningWarp.value = true
            val current = settings.value.warpAccount
            val res = warpClient.bindLicenseKey(current, licenseKey)
            _isScanningWarp.value = false
            res.onSuccess { updated ->
                preferences.saveWarpAccount(updated)
                showMessage("WARP+ license bound successfully")
            }.onFailure { err ->
                showMessage(err.message ?: "License binding failed")
            }
        }
    }

    fun scanCleanWarpEndpoints() {
        viewModelScope.launch {
            _isScanningWarp.value = true
            val results = warpClient.scanCleanEndpoints()
            _warpEndpoints.value = results
            _isScanningWarp.value = false
            if (results.isEmpty()) {
                showMessage("No direct Cloudflare endpoints responded")
            } else {
                showMessage("Found ${results.size} clean WARP endpoints")
            }
        }
    }

    fun applyWarpEndpoint(endpoint: String) {
        viewModelScope.launch {
            val current = settings.value.warpAccount
            preferences.saveWarpAccount(current.copy(endpoint = endpoint))
            val warpServer = repository.getAllServersOnce().firstOrNull { it.protocol == VpnProtocol.WARP }
            if (warpServer != null) {
                val host = endpoint.substringBefore(":")
                val port = endpoint.substringAfter(":", "2408").toIntOrNull() ?: 2408
                repository.updateServer(warpServer.copy(host = host, port = port))
            }
            showMessage("WARP endpoint updated to $endpoint")
        }
    }

    fun setLanguage(language: AppLanguage) {
        viewModelScope.launch { preferences.setLanguage(language) }
    }

    fun toggleLanguage() {
        val next = if (settings.value.language == AppLanguage.PERSIAN) AppLanguage.ENGLISH else AppLanguage.PERSIAN
        setLanguage(next)
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { preferences.setThemeMode(mode) }
    }

    fun setDns(preset: DnsPreset, customPrimary: String? = null, customSecondary: String? = null) {
        viewModelScope.launch { preferences.setDns(preset, customPrimary, customSecondary) }
    }

    fun setBypassToggles(smartBypass: Boolean, obfuscation: Boolean, wgOverXray: Boolean) {
        viewModelScope.launch {
            preferences.setWireGuardBypassOptions(smartBypass, obfuscation, wgOverXray)
        }
    }

    fun setKillSwitch(enabled: Boolean) {
        viewModelScope.launch { preferences.setKillSwitch(enabled) }
    }

    fun setAutoReconnect(enabled: Boolean) {
        viewModelScope.launch { preferences.setAutoReconnect(enabled) }
    }

    fun setSplitTunnel(mode: SplitTunnelMode, packages: Set<String>) {
        viewModelScope.launch { preferences.setSplitTunnel(mode, packages) }
    }

    fun loadInstalledAppsIfNeeded() {
        if (_installedApps.value.isNotEmpty()) return
        viewModelScope.launch {
            _installedApps.value = orchestrator.loadLaunchableApps()
        }
    }

    fun clearLogs() {
        viewModelScope.launch { repository.clearLogs() }
    }

    fun consumeToast() {
        _toastMessage.value = null
    }

    private fun showMessage(msg: String) {
        _toastMessage.value = msg
    }
}
