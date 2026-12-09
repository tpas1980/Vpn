package com.example.vpn

import android.content.Context
import android.content.Intent
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import com.wireguard.config.InetNetwork
import com.wireguard.config.Interface
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.StringReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import kotlin.random.Random

class WireGuardManager(private val context: Context) {

    private val backend = GoBackend(context.applicationContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var monitorJob: Job? = null

    private val tunnel = object : Tunnel {
        override fun getName(): String = "aegis_wg0"
        override fun onStateChange(newState: Tunnel.State) {
            _isUp.value = (newState == Tunnel.State.UP)
        }
    }

    private val _isUp = MutableStateFlow(false)
    val isUp: StateFlow<Boolean> = _isUp.asStateFlow()

    private val _rxBps = MutableStateFlow(0L)
    val rxBps: StateFlow<Long> = _rxBps.asStateFlow()

    private val _txBps = MutableStateFlow(0L)
    val txBps: StateFlow<Long> = _txBps.asStateFlow()

    private val _totalRx = MutableStateFlow(0L)
    val totalRx: StateFlow<Long> = _totalRx.asStateFlow()

    private val _totalTx = MutableStateFlow(0L)
    val totalTx: StateFlow<Long> = _totalTx.asStateFlow()

    fun prepareVpnIntent(): Intent? = GoBackend.VpnService.prepare(context)

    suspend fun startTunnel(
        rawConfText: String,
        endpointOverride: String?,
        dnsPrimary: String,
        dnsSecondary: String,
        splitMode: String,
        splitPackages: Set<String>,
        obfuscatePreHandshake: Boolean,
        handshakeTimeoutMs: Long = 5500L
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            stopTunnel()

            val extras = ConfigParser.buildWireGuardConfWithOverrides(
                baseConf = rawConfText,
                endpointOverride = endpointOverride,
                dnsPrimary = dnsPrimary,
                dnsSecondary = dnsSecondary,
                mtuOverride = if (obfuscatePreHandshake) 1280 else null,
                keepaliveSeconds = if (obfuscatePreHandshake) 15 else null
            )

            if (obfuscatePreHandshake && extras.endpointHost.isNotBlank()) {
                sendObfuscationJunkPackets(extras.endpointHost, extras.endpointPort)
            }

            val parsedConfig = Config.parse(BufferedReader(StringReader(extras.cleanConfText)))
            val modifiedConfig = applySplitTunnelToConfig(parsedConfig, splitMode, splitPackages)

            backend.setState(tunnel, Tunnel.State.UP, modifiedConfig)
            _isUp.value = true

            // Verify real WireGuard handshake RX bytes arrive (detects ISP silent UDP drop!)
            val deadline = System.currentTimeMillis() + handshakeTimeoutMs
            var rxVerified = false
            while (System.currentTimeMillis() < deadline) {
                delay(450L)
                val stats = runCatching { backend.getStatistics(tunnel) }.getOrNull()
                if (stats != null && stats.totalRx() > 0L) {
                    rxVerified = true
                    break
                }
            }
            if (!rxVerified) {
                backend.setState(tunnel, Tunnel.State.DOWN, null)
                _isUp.value = false
                throw IllegalStateException("WireGuard handshake timeout (ISP UDP drop or blocked endpoint)")
            }

            startStatsPolling()
        }
    }

    suspend fun stopTunnel() = withContext(Dispatchers.IO) {
        monitorJob?.cancel()
        monitorJob = null
        runCatching {
            if (backend.getState(tunnel) != Tunnel.State.DOWN) {
                backend.setState(tunnel, Tunnel.State.DOWN, null)
            }
        }
        _isUp.value = false
        _rxBps.value = 0L
        _txBps.value = 0L
    }

    private fun startStatsPolling() {
        monitorJob?.cancel()
        monitorJob = scope.launch {
            var prevRx = 0L
            var prevTx = 0L
            while (isActive && _isUp.value) {
                delay(1000L)
                val stats = runCatching { backend.getStatistics(tunnel) }.getOrNull() ?: continue
                val curRx = stats.totalRx()
                val curTx = stats.totalTx()
                _totalRx.value = curRx
                _totalTx.value = curTx
                _rxBps.value = (curRx - prevRx).coerceAtLeast(0L)
                _txBps.value = (curTx - prevTx).coerceAtLeast(0L)
                prevRx = curRx
                prevTx = curTx
            }
        }
    }

    private fun sendObfuscationJunkPackets(host: String, port: Int) {
        // AmneziaWG-inspired decoy UDP junk packets to confuse stateful DPI handshake classifiers
        runCatching {
            val addr = InetAddress.getByName(host)
            DatagramSocket().use { socket ->
                socket.soTimeout = 400
                repeat(4) { idx ->
                    val size = Random.nextInt(48, 128)
                    val junk = Random.nextBytes(size)
                    // Avoid standard WG packet type bytes (0x01..0x04) in header
                    junk[0] = (0x09 + idx).toByte()
                    socket.send(DatagramPacket(junk, junk.size, addr, port))
                    Thread.sleep(25L)
                }
            }
        }
    }

    private fun applySplitTunnelToConfig(
        original: Config,
        splitMode: String,
        splitPackages: Set<String>
    ): Config {
        val origIf = original.`interface`
        val ifBuilder = Interface.Builder()
            .parsePrivateKey(origIf.keyPair.privateKey.toBase64())

        origIf.addresses.forEach { net: InetNetwork -> ifBuilder.addAddress(net) }
        origIf.dnsServers.forEach { dns -> ifBuilder.addDnsServer(dns) }
        origIf.mtu.ifPresent { m -> ifBuilder.setMtu(m) }

        when (splitMode) {
            "BYPASS_SELECTED" -> {
                splitPackages.forEach { ifBuilder.excludeApplication(it) }
                ifBuilder.excludeApplication(context.packageName)
            }
            "ONLY_SELECTED" -> {
                splitPackages.filter { it != context.packageName }.forEach { ifBuilder.includeApplication(it) }
            }
            else -> {
                ifBuilder.excludeApplication(context.packageName)
            }
        }

        val cfgBuilder = Config.Builder().setInterface(ifBuilder.build())
        original.peers.forEach { cfgBuilder.addPeer(it) }
        return cfgBuilder.build()
    }
}
